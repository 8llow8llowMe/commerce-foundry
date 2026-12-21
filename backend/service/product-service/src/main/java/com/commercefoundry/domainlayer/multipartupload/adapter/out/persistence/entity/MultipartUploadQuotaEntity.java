package com.commercefoundry.domainlayer.multipartupload.adapter.out.persistence.entity;

import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "multipart_upload_quota", check = @CheckConstraint(name = "ck_multipart_upload_quota_id", constraint = "id = 1"))
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class MultipartUploadQuotaEntity {
    @Id
    @Column(comment = "격리 버킷 quota 예약을 직렬화하는 DB별 단일 행")
    private Integer id;
}
