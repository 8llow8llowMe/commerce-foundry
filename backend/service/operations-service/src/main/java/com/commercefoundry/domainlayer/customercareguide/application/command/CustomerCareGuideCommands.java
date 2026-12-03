package com.commercefoundry.domainlayer.customercareguide.application.command;

public final class CustomerCareGuideCommands {

    private CustomerCareGuideCommands() {}

    public record SaveDraft(String locale, Long expectedVersion, String deliveryPeriodText, String exchangeReturnText) {}

    public record Publish(String locale, Long expectedVersion, boolean reviewConfirmed) {}
}
