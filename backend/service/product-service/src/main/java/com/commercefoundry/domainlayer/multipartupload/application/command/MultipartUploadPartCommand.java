package com.commercefoundry.domainlayer.multipartupload.application.command;

public record MultipartUploadPartCommand(int partNumber, String etag) {
}
