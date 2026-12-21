package com.commercefoundry.domainlayer.multipartupload.adapter.in.admin.controller;

import com.commercefoundry.common.config.SwaggerSecurityConfigurer;
import com.commercefoundry.common.dto.Response;
import com.commercefoundry.domainlayer.multipartupload.adapter.in.admin.dto.request.MultipartUploadRequest;
import com.commercefoundry.domainlayer.multipartupload.adapter.in.admin.dto.response.MultipartUploadResponse;
import com.commercefoundry.domainlayer.multipartupload.application.port.in.MultipartUploadAdminUseCase;
import com.commercefoundry.security.audit.AdminAudited;
import com.commercefoundry.security.principal.AdminAuthority;
import com.commercefoundry.security.principal.MemberPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "[어드민] 전시 멀티파트 업로드", description = "대용량 파일을 조각으로 전송하고 비공개 저장소에 격리한다.")
@SecurityRequirement(name = SwaggerSecurityConfigurer.BEARER_AUTH)
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/admin/displays/multipart-uploads")
public class MultipartUploadAdminController {
    private final MultipartUploadAdminUseCase useCase;

    @Operation(summary = "멀티파트 업로드 세션 생성", description = "같은 관리자와 멱등 키, 파일 설명으로 재호출하면 같은 세션을 반환한다.")
    @AdminAudited(action = "MULTIPART_UPLOAD_CREATE")
    @PreAuthorize(AdminAuthority.CATALOG_MANAGE)
    @PostMapping
    public ResponseEntity<Response<MultipartUploadResponse.Session>> create(
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "세션 생성 멱등 키(UUID)", required = true)
        @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
        @Valid @RequestBody MultipartUploadRequest.Create request
    ) {
        var created = useCase.create(member.memberId(), idempotencyKey, request.contentType(), request.contentLength());
        return ResponseEntity.status(created.created() ? HttpStatus.CREATED : HttpStatus.OK).cacheControl(CacheControl.noStore())
            .body(Response.success(created.session()));
    }

    @Operation(summary = "멀티파트 업로드 상태 조회", description = "인증된 업로드 소유자의 세션을 조회한다.")
    @PreAuthorize(AdminAuthority.CATALOG_MANAGE)
    @GetMapping("/{sessionId}")
    public ResponseEntity<Response<MultipartUploadResponse.Session>> get(
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "업로드 세션 UUID") @PathVariable UUID sessionId
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(useCase.get(member.memberId(), sessionId)));
    }

    @Operation(summary = "재개할 멀티파트의 저장된 조각 조회", description = "인증된 소유자의 전송 중 세션에서 다시 전송하지 않아도 되는 조각을 조회한다.")
    @PreAuthorize(AdminAuthority.CATALOG_MANAGE)
    @GetMapping("/{sessionId}/parts")
    public ResponseEntity<Response<MultipartUploadResponse.UploadedParts>> uploadedParts(
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "업로드 세션 UUID") @PathVariable UUID sessionId
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(useCase.uploadedParts(member.memberId(), sessionId)));
    }

    @Operation(summary = "조각 PUT URL 발급", description = "최초 발급 시 조각의 SHA-256 체크섬을 고정한다.")
    @AdminAudited(action = "MULTIPART_UPLOAD_PART_ISSUE")
    @PreAuthorize(AdminAuthority.CATALOG_MANAGE)
    @PostMapping("/{sessionId}/parts/{partNumber}")
    public ResponseEntity<Response<MultipartUploadResponse.PartTicket>> issuePart(
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "업로드 세션 UUID") @PathVariable UUID sessionId,
        @Parameter(description = "1부터 시작하는 조각 번호") @PathVariable int partNumber,
        @Valid @RequestBody MultipartUploadRequest.IssuePart request
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(Response.success(useCase.issuePart(member.memberId(), sessionId, partNumber, request.checksumSha256())));
    }

    @Operation(summary = "멀티파트 업로드 완료", description = "저장소의 조각을 검증하고 비공개 공간에서 조립한다.")
    @AdminAudited(action = "MULTIPART_UPLOAD_COMPLETE")
    @PreAuthorize(AdminAuthority.CATALOG_MANAGE)
    @PostMapping("/{sessionId}/complete")
    public ResponseEntity<Response<MultipartUploadResponse.Session>> complete(
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "업로드 세션 UUID") @PathVariable UUID sessionId,
        @Valid @RequestBody MultipartUploadRequest.Complete request
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(Response.success(useCase.complete(member.memberId(), sessionId, request.toCommand())));
    }

    @Operation(summary = "멀티파트 업로드 취소", description = "미완료 조각을 정리하고 동일 요청은 취소 상태를 재응답한다.")
    @AdminAudited(action = "MULTIPART_UPLOAD_CANCEL")
    @PreAuthorize(AdminAuthority.CATALOG_MANAGE)
    @DeleteMapping("/{sessionId}")
    public ResponseEntity<Response<MultipartUploadResponse.Session>> cancel(
        @AuthenticationPrincipal MemberPrincipal member,
        @Parameter(description = "업로드 세션 UUID") @PathVariable UUID sessionId
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Response.success(useCase.cancel(member.memberId(), sessionId)));
    }
}
