package com.data.datafusion.web.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.data.datafusion.domain.DataApi;
import com.data.datafusion.service.DataApiDocumentService;
import com.data.datafusion.service.DataApiExecuteService;
import com.data.datafusion.service.DataApiService;
import com.data.datafusion.service.dto.DataApiDTO;
import com.data.datafusion.service.dto.DataApiDebugRequestDTO;
import com.data.datafusion.web.rest.errors.BadRequestAlertException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;

/**
 * {@link DataApiResource} 调试接口单元测试。
 */
class DataApiResourceTest {

    private DataApiExecuteService dataApiExecuteService;

    private DataApiDocumentService dataApiDocumentService;

    private DataApiResource resource;

    @BeforeEach
    void setUp() {
        dataApiExecuteService = mock(DataApiExecuteService.class);
        dataApiDocumentService = mock(DataApiDocumentService.class);
        resource = new DataApiResource(mock(DataApiService.class), dataApiExecuteService, dataApiDocumentService);
    }

    @Test
    void shouldReturnDebugResult() {
        DataApiDTO dto = new DataApiDTO();
        dto.setSourceType(DataApi.SOURCE_TYPE_API);
        DataApiDebugRequestDTO request = new DataApiDebugRequestDTO();
        request.setDataApi(dto);
        request.setParams(Map.of("status", "PAID"));
        when(dataApiExecuteService.debugInvoke(any(), any())).thenReturn(Map.of("code", 0, "message", "success"));

        ResponseEntity<Map<String, Object>> response = resource.debugDataApi(request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).containsEntry("code", 0);
        verify(dataApiExecuteService).debugInvoke(dto, request.getParams());
    }

    @Test
    void shouldRejectMissingDataApiConfiguration() {
        DataApiDebugRequestDTO request = new DataApiDebugRequestDTO();

        assertThatThrownBy(() -> resource.debugDataApi(request)).isInstanceOf(BadRequestAlertException.class);
    }

    @Test
    void shouldExportMarkdownDocument() {
        byte[] content = "# order_query".getBytes(StandardCharsets.UTF_8);
        when(dataApiDocumentService.generate(eq("api-1"), eq(DataApiDocumentService.DocumentFormat.MARKDOWN), anyString()))
            .thenReturn(Optional.of(new DataApiDocumentService.DocumentFile("order_query-api.md", "text/markdown;charset=UTF-8", content)));

        ResponseEntity<byte[]> response = resource.exportDocument("api-1", "markdown");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.parseMediaType("text/markdown;charset=UTF-8"));
        assertThat(response.getHeaders().getFirst("Content-Disposition")).contains("order_query-api.md");
        assertThat(response.getBody()).isEqualTo(content);
    }

    @Test
    void shouldExportOpenApiDocument() {
        byte[] content = "{\"openapi\":\"3.0.3\"}".getBytes(StandardCharsets.UTF_8);
        when(dataApiDocumentService.generate(eq("api-1"), eq(DataApiDocumentService.DocumentFormat.OPENAPI), anyString()))
            .thenReturn(Optional.of(new DataApiDocumentService.DocumentFile("order_query-openapi.json", "application/json;charset=UTF-8", content)));

        ResponseEntity<byte[]> response = resource.exportDocument("api-1", "openapi");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.parseMediaType("application/json;charset=UTF-8"));
        assertThat(response.getBody()).isEqualTo(content);
    }

    @Test
    void shouldRejectUnsupportedDocumentFormat() {
        assertThatThrownBy(() -> resource.exportDocument("api-1", "pdf")).isInstanceOf(BadRequestAlertException.class);
    }

    @Test
    void shouldReturnNotFoundWhenDocumentServiceIsMissing() {
        when(dataApiDocumentService.generate(eq("missing"), any(), anyString())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> resource.exportDocument("missing", "markdown"))
            .isInstanceOf(ResponseStatusException.class)
            .hasMessageContaining("404");
    }
}
