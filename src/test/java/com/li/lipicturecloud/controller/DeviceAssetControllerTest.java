package com.li.lipicturecloud.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.li.lipicturecloud.application.device.*;
import com.li.lipicturecloud.domain.recall.AssetStatus;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.util.*;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class DeviceAssetControllerTest {
    final DeviceContext dev = new DeviceContext(7,9,"pc");
    final DeviceAssetIngestService service = mock(DeviceAssetIngestService.class);
    final DeviceAssetDeletionService deletion = mock(DeviceAssetDeletionService.class);
    final MockMvc api = MockMvcBuilders.standaloneSetup(new DeviceController(mock(DeviceSourceService.class),service,deletion))
            .setControllerAdvice(new DeviceApiAdvice()).build();

    @Test void deleteReturns204WithoutBody() throws Exception {
        api.perform(delete("/device/assets/8").requestAttr(DeviceContext.ATTR,dev))
                .andExpect(status().isNoContent()).andExpect(content().string(""));
        verify(deletion).deleteOne(dev,8);
    }

    @Test void deleteRetryHeader() throws Exception {
        doThrow(new DeviceApiException(HttpStatus.SERVICE_UNAVAILABLE,"RETRY_LATER",60L))
                .when(deletion).deleteOne(dev,8);
        api.perform(delete("/device/assets/8").requestAttr(DeviceContext.ATTR,dev))
                .andExpect(status().isServiceUnavailable()).andExpect(header().string("Retry-After","60"));
    }

    @Test void base64IsBoundToBytes() throws Exception {
        when(service.ingest(eq(dev),any())).thenReturn(new IngestResult(8,AssetStatus.READY,false));
        api.perform(post("/device/assets").requestAttr(DeviceContext.ATTR,dev)
                .contentType("application/json").content("{\"image\":\"/9gA\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("READY"));
        verify(service).ingest(eq(dev),argThat(r -> Arrays.equals(r.image(),new byte[]{-1,-40,0})));
    }

    @Test void invalidBase64Is400() throws Exception {
        api.perform(post("/device/assets").requestAttr(DeviceContext.ATTR,dev)
                .contentType("application/json").content("{\"image\":\"!!!\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value("BAD_UPLOAD"));
        verifyNoInteractions(service);
    }

    @Test void lookupRejectsMoreThan500() throws Exception {
        for (var hashes : List.of(Collections.nCopies(501,"a".repeat(64)),List.of("invalid"))) {
            api.perform(post("/device/assets/lookup").requestAttr(DeviceContext.ATTR,dev)
                    .contentType("application/json").content(new ObjectMapper().writeValueAsBytes(Map.of("hashes",hashes))))
                    .andExpect(status().isBadRequest());
        }
        verifyNoInteractions(service);
    }

    @Test void retryAfterHeadersArePresent() throws Exception {
        when(service.ingest(eq(dev),any())).thenThrow(new DeviceApiException(HttpStatus.SERVICE_UNAVAILABLE,"RETRY_LATER",60L));
        api.perform(post("/device/assets").requestAttr(DeviceContext.ATTR,dev)
                .contentType("application/json").content("{}")).andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After","60")).andExpect(jsonPath("$.message").value("RETRY_LATER"));
    }
}
