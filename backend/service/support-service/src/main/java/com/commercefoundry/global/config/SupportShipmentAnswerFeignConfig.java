package com.commercefoundry.global.config;

import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportOwnedOrderClient;
import com.commercefoundry.domainlayer.conversation.adapter.out.client.feign.SupportOwnedShipmentClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "support.shipment-answer", name = "enabled", havingValue = "true")
@EnableFeignClients(clients = {SupportOwnedOrderClient.class, SupportOwnedShipmentClient.class})
public class SupportShipmentAnswerFeignConfig {
}
