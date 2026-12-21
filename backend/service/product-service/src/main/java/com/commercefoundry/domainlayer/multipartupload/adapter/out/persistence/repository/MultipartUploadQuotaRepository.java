package com.commercefoundry.domainlayer.multipartupload.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.multipartupload.adapter.out.persistence.entity.MultipartUploadQuotaEntity;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface MultipartUploadQuotaRepository extends JpaRepository<MultipartUploadQuotaEntity, Integer> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select quota from MultipartUploadQuotaEntity quota where quota.id = 1")
    Optional<MultipartUploadQuotaEntity> lockSingleton();
}
