package com.commercefoundry.domainlayer.multipartupload.adapter.in.admin.dto.request;

import com.commercefoundry.domainlayer.multipartupload.application.command.MultipartUploadPartCommand;
import com.commercefoundry.domainlayer.multipartupload.application.exception.MultipartUploadValidationMessage;
import com.commercefoundry.global.properties.MultipartUploadProperties;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.List;

public final class MultipartUploadRequest {

    private MultipartUploadRequest() {
    }

    public record Create(
        @Schema(description = "파일 MIME", example = "video/mp4")
        @NotBlank(message = MultipartUploadValidationMessage.CONTENT_TYPE)
        @Size(max = 32, message = MultipartUploadValidationMessage.CONTENT_TYPE)
        String contentType,

        @Schema(description = "파일 전체 크기(바이트)", example = "1073741824")
        @Positive(message = MultipartUploadValidationMessage.CONTENT_LENGTH)
        long contentLength
    ) {
    }

    public record IssuePart(
        @Schema(description = "조각의 SHA-256 체크섬. 32바이트 다이제스트를 표준 Base64로 인코딩한다.")
        @NotBlank(message = MultipartUploadValidationMessage.CHECKSUM)
        @Size(min = 44, max = 44, message = MultipartUploadValidationMessage.CHECKSUM)
        String checksumSha256
    ) {
    }

    public record Complete(
        @Schema(description = "성공한 PUT 응답의 조각 번호와 ETag 목록")
        @NotNull(message = MultipartUploadValidationMessage.PARTS)
        @Size(min = 1, max = MultipartUploadProperties.MAX_PARTS, message = MultipartUploadValidationMessage.PARTS)
        List<@NotNull(message = MultipartUploadValidationMessage.PART) @Valid Part> parts
    ) {

        public List<MultipartUploadPartCommand> toCommand() {
            return parts.stream().map(part -> new MultipartUploadPartCommand(part.partNumber(), part.etag())).toList();
        }
    }

    public record Part(
        @Schema(description = "조각 번호(1부터 시작)", example = "1")
        @Positive(message = MultipartUploadValidationMessage.PART_NUMBER)
        int partNumber,

        @Schema(description = "저장소 조각 PUT 응답의 ETag")
        @NotBlank(message = MultipartUploadValidationMessage.ETAG)
        @Size(max = MultipartUploadPartCommand.MAX_ETAG_LENGTH, message = MultipartUploadValidationMessage.ETAG)
        String etag
    ) {
    }
}
