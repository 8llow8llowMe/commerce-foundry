package com.commercefoundry.global.config;

import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportPublicCatalogClient;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableFeignClients(clients = SupportPublicCatalogClient.class)
public class SupportPublicCatalogFeignConfig {
}
