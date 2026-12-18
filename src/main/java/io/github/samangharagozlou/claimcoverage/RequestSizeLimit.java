package io.github.samangharagozlou.claimcoverage;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.RequestBodyAdviceAdapter;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Type;

/** Bound the JSON body before deserialization, including requests without Content-Length. */
@ControllerAdvice(assignableTypes = CoverageController.class)
final class RequestSizeLimit extends RequestBodyAdviceAdapter {
    static final class TooLarge extends RuntimeException {}

    private final int maxBytes;

    RequestSizeLimit(@Value("${coverage.max-request-bytes}") int maxBytes) {
        if (maxBytes < 1 || maxBytes == Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Invalid coverage.max-request-bytes");
        }
        this.maxBytes = maxBytes;
    }

    @Override
    public boolean supports(MethodParameter parameter, Type type, Class<? extends HttpMessageConverter<?>> converter) {
        return true;
    }

    @Override
    public HttpInputMessage beforeBodyRead(HttpInputMessage input, MethodParameter parameter, Type type,
                                           Class<? extends HttpMessageConverter<?>> converter) throws IOException {
        if (input.getHeaders().getContentLength() > maxBytes) throw new TooLarge();
        byte[] bytes = input.getBody().readNBytes(maxBytes + 1);
        if (bytes.length > maxBytes) throw new TooLarge();
        return new HttpInputMessage() {
            @Override
            public HttpHeaders getHeaders() {
                return input.getHeaders();
            }

            @Override
            public InputStream getBody() {
                return new ByteArrayInputStream(bytes);
            }
        };
    }
}
