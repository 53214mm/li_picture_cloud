package com.li.lipicturecloud.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.li.lipicturecloud.application.document.DocumentContents;
import com.li.lipicturecloud.application.recall.RecallImageSource;
import com.li.lipicturecloud.application.recall.TextDocumentSource;
import com.li.lipicturecloud.domain.recall.Asset;
import com.li.lipicturecloud.manager.CosManager;
import com.li.lipicturecloud.mapper.DocumentMapper;
import com.li.lipicturecloud.model.entity.Document;
import com.qcloud.cos.exception.CosServiceException;
import com.qcloud.cos.model.COSObject;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class TextDocumentRecallConfigurationTest {
    final DocumentMapper mapper = mock(DocumentMapper.class);
    final CosManager cos = mock(CosManager.class);
    final TextDocumentSource source = TextDocumentRecallConfiguration.source(mapper, cos, new DocumentContents(new ObjectMapper()));
    final Asset asset = mock(Asset.class);

    void document(Long spaceId) {
        var doc = new Document();
        doc.setFormat("DOCX"); doc.setPageCount(1);
        doc.setId(70L); doc.setSpaceId(spaceId); doc.setCosKey("document/5/k.docx");
        when(mapper.selectById(70L)).thenReturn(doc);
    }
    void blocks(String json) {
        var object = new COSObject();
        object.setObjectContent(new com.qcloud.cos.model.COSObjectInputStream(
                new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)), mock(org.apache.http.client.methods.HttpRequestBase.class)));
        when(cos.getObject("document/5/k.docx.blocks.json")).thenReturn(object);
    }

    { when(asset.documentId()).thenReturn(70L); when(asset.spaceId()).thenReturn(5L); }

    @Test void onlyAMissingOrMovedDocumentCountsAsGone() {
        assertThatThrownBy(() -> source.load(asset)).isInstanceOf(RecallImageSource.GoneException.class);   // 行不在
        document(6L);
        assertThatThrownBy(() -> source.load(asset)).isInstanceOf(RecallImageSource.GoneException.class);   // 换了空间
        verifyNoInteractions(cos);
    }

    @Test void missingOrBadBlockFileOfAnExistingDocumentIsAnOrdinaryFailure() {
        document(5L);
        var notFound = new CosServiceException("missing");
        notFound.setStatusCode(404);
        when(cos.getObject("document/5/k.docx.blocks.json")).thenThrow(notFound);
        assertThatThrownBy(() -> source.load(asset)).isNotInstanceOf(RecallImageSource.GoneException.class);
        reset(cos);
        blocks("{\"version\":2,\"format\":\"DOCX\",\"blocks\":[]}");
        assertThatThrownBy(() -> source.load(asset)).isNotInstanceOf(RecallImageSource.GoneException.class);
    }

    @Test void validBlockFileIsRead() {
        document(5L);
        blocks("{\"version\":1,\"format\":\"DOCX\",\"blocks\":[{\"no\":1,\"type\":\"p\",\"level\":0,\"text\":\"正文\"}]}");
        assertThat(source.load(asset).blocks()).singleElement().satisfies(b -> assertThat(b.text()).isEqualTo("正文"));
    }
}
