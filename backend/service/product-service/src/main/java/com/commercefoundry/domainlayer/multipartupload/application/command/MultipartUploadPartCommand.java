package com.commercefoundry.domainlayer.multipartupload.application.command;

public record MultipartUploadPartCommand(int partNumber, String etag) {
    public static final int MAX_ETAG_LENGTH = 128;
}
