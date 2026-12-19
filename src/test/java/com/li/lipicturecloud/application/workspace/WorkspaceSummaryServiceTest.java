package com.li.lipicturecloud.application.workspace;

import com.li.lipicturecloud.config.RecallProperties;
import com.li.lipicturecloud.manager.auth.SpaceAuthorizationManager;
import com.li.lipicturecloud.manager.auth.SpaceUserAuthManager;
import com.li.lipicturecloud.manager.auth.model.AuthorizationSubject;
import com.li.lipicturecloud.mapper.WorkspaceSummaryMapper;
import com.li.lipicturecloud.mapper.WorkspaceSummaryMapper.Access;
import com.li.lipicturecloud.mapper.WorkspaceSummaryMapper.Total;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.*;

class WorkspaceSummaryServiceTest {
    private final WorkspaceSummaryMapper mapper = mock(WorkspaceSummaryMapper.class);
    private final WorkspacePictureRouting routing = mock(WorkspacePictureRouting.class);
    private final RecallProperties recall = mock(RecallProperties.class);
    private final AuthorizationSubject viewer = AuthorizationSubject.user(11L);
    private final WorkspaceSummaryService service = new WorkspaceSummaryService(mapper,
            new SpaceAuthorizationManager(new SpaceUserAuthManager()), routing, recall);

    @Test void splitsDynamicInListsBeforeReadingAndKeepsAVisibleTeamOnlyOnce() {
        when(routing.groupCount()).thenReturn(4);
        var owned = new Access(12L, 11L, 1, "admin");
        when(mapper.owned(11)).thenReturn(List.of(owned));
        when(mapper.joined(11)).thenReturn(List.of(owned, new Access(13L, 90L, 1, "viewer"),
                new Access(17L, 91L, 1, "editor")));
        when(mapper.countPictures(List.of(13L, 17L))).thenReturn(List.of(new Total(13, 2)));
        when(mapper.classifyPictures(List.of(13L, 17L)))
                .thenReturn(List.of(new WorkspaceSummaryMapper.Classification(13, 2, 0, 2, 0)));
        var result = service.summarize(viewer);
        assertThat(result.complete()).isTrue();
        assertThat(result.spaces()).containsExactly(
                new WorkspaceSummary.Space("12", "owned", true, 0, 0, 0, 0, 0),
                new WorkspaceSummary.Space("13", "joined", false, 2, 0, 2, 0, 0),
                new WorkspaceSummary.Space("17", "joined", true, 0, 0, 0, 0, 0));
        verify(mapper).countPictures(List.of(12L));
        verify(mapper).countPictures(List.of(13L, 17L));
        verify(mapper, times(2)).countPictures(anyList());
    }

    @Test void missingShardMustNeverBecomeAnEmptyWorkspace() {
        when(mapper.owned(11)).thenReturn(List.of(new Access(12L, 11L, 0, null)));
        when(routing.groupCount()).thenReturn(4);
        when(mapper.countPictures(anyList())).thenThrow(new DataAccessResourceFailureException("offline"));
        var result = service.summarize(viewer);
        assertThat(result.complete()).isFalse();
        assertThat(result.spaces()).containsExactly(
                new WorkspaceSummary.Space("12", "owned", true, null, null, null, null, null));
    }

    @Test void onlySuccessfulEmptyScopeMayProveNoSpacesAndNeverQueriesOriginals() {
        when(recall.enabled()).thenReturn(true);
        assertThat(service.summarize(viewer)).isEqualTo(new WorkspaceSummary(true, true, List.of()));
        when(mapper.joined(11)).thenThrow(new DataAccessResourceFailureException("offline"));
        assertThat(service.summarize(viewer)).isEqualTo(new WorkspaceSummary(false, true, List.of()));
        verifyNoInteractions(routing);
        verify(mapper, never()).countPictures(anyList());
        verify(mapper, never()).countDocuments(anyList());
    }

    @Test void unknownRoutingOrContradictoryOriginalsNeverAuthorizeZero() {
        when(mapper.owned(11)).thenReturn(List.of(new Access(12L, 11L, 0, null)));
        when(routing.groupCount()).thenReturn(0, 1);
        assertThat(service.summarize(viewer).complete()).isFalse();
        verify(mapper, never()).countPictures(anyList());
        when(mapper.countPictures(anyList())).thenReturn(List.of(new Total(12, -1)))
                .thenReturn(List.of(new Total(12, 1), new Total(12, 2)))
                .thenReturn(List.of(new Total(88, 1)));
        for (int i = 0; i < 3; i++) {
            assertThat(service.summarize(viewer).spaces().getFirst().originals()).isNull();
        }
    }

    @Test void missingOrInconsistentClassificationPreservesTheIndependentTotal() {
        when(routing.groupCount()).thenReturn(1);
        when(mapper.owned(11)).thenReturn(List.of(new Access(12L, 11L, 0, null)));
        when(mapper.countDocuments(anyList())).thenReturn(List.of(new Total(12, 1)));
        when(mapper.classifyDocuments(anyList())).thenReturn(List.of())
                .thenReturn(List.of(new WorkspaceSummaryMapper.Classification(12, 1, 1, 1, 0)))
                .thenReturn(List.of(new WorkspaceSummaryMapper.Classification(12, 2, 2, 0, 0)))
                .thenThrow(new DataAccessResourceFailureException("offline"));
        for (int i = 0; i < 4; i++) {
            var result = service.summarize(viewer);
            assertThat(result.complete()).isTrue();
            assertThat(result.spaces()).containsExactly(
                    new WorkspaceSummary.Space("12", "owned", true, 1, null, null, null, null));
        }
    }

    @Test void groupsBeforeChunkingAndDoesNotQueryForEverySpace() {
        when(routing.groupCount()).thenReturn(4);
        var teams = java.util.stream.LongStream.range(0, 201)
                .mapToObj(i -> new Access(1 + i * 4, 72L, 1, "viewer")).toList();
        when(mapper.joined(11)).thenReturn(teams);
        var result = service.summarize(viewer);
        assertThat(result.spaces()).hasSize(201);
        verify(mapper, times(2)).countPictures(anyList());
        verify(mapper, times(2)).countDocuments(anyList());
        verify(mapper, never()).classifyPictures(anyList());
    }

    @Test void classificationMustStayInsideTheAuthorizedBatch() {
        when(routing.groupCount()).thenReturn(1);
        when(mapper.owned(11)).thenReturn(List.of(new Access(12L, 11L, 0, null)));
        when(mapper.countPictures(anyList())).thenReturn(List.of(new Total(12, 1)));
        when(mapper.classifyPictures(anyList())).thenReturn(List.of(
                new WorkspaceSummaryMapper.Classification(12, 1, 1, 0, 0),
                new WorkspaceSummaryMapper.Classification(88, 2, 1, 0, 1)));
        var result = service.summarize(viewer);
        assertThat(result.complete()).isTrue();
        assertThat(result.spaces()).containsExactly(
                new WorkspaceSummary.Space("12", "owned", true, 1, null, null, null, null));
    }

    @Test void conflictingRolesAndUnknownMembershipsDoNotProduceACompleteScope() {
        var team = new Access(12L, 11L, 1, "admin");
        when(mapper.owned(11)).thenReturn(List.of(team));
        when(mapper.joined(11)).thenReturn(List.of(new Access(12L, 11L, 1, "viewer")))
                .thenReturn(List.of(new Access(13L, 90L, 1, "unknown")));
        for (int i = 0; i < 2; i++) {
            assertThat(service.summarize(viewer)).isEqualTo(new WorkspaceSummary(false, false, List.of()));
        }
        verifyNoInteractions(routing);
    }
}
