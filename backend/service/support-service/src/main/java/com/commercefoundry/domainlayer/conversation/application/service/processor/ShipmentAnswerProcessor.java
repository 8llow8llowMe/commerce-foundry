package com.commercefoundry.domainlayer.conversation.application.service.processor;

import com.commercefoundry.domainlayer.conversation.application.port.out.OwnedShipmentQueryPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.OwnedShipmentQueryPort.OrderStage;
import com.commercefoundry.domainlayer.conversation.application.port.out.OwnedShipmentQueryPort.ShipmentState;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationLocale;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "support.shipment-answer", name = "enabled", havingValue = "true")
public class ShipmentAnswerProcessor {
    private final OwnedShipmentQueryPort queries;

    public Answer resolve(long orderId, long owner) {
        try {
            return switch (queries.findOrder(orderId, owner).orElse(OrderStage.UNAVAILABLE)) {
                case BEFORE_SHIPMENT -> Answer.BEFORE_SHIPMENT;
                case UNAVAILABLE -> Answer.UNAVAILABLE;
                case SHIPPING -> queries.findShipment(orderId, owner).map(ShipmentAnswerProcessor::forShipment).orElse(Answer.UNAVAILABLE);
                case DELIVERED -> queries.findShipment(orderId, owner).filter(ShipmentState.DELIVERED::equals)
                    .map(ShipmentAnswerProcessor::forShipment).orElse(Answer.UNAVAILABLE);
            };
        } catch (RuntimeException failure) {
            log.warn("Support shipment lookup failed. type={}", failure.getClass().getSimpleName());
            return Answer.DEPENDENCY_FAILURE;
        }
    }

    private static Answer forShipment(ShipmentState shipment) {
        return switch (shipment) {
            case SHIPPED -> Answer.SHIPPED;
            case IN_TRANSIT -> Answer.IN_TRANSIT;
            case DELIVERED -> Answer.DELIVERED;
        };
    }

    public enum Answer {
        BEFORE_SHIPMENT("주문 내역상 출고 전입니다. 주문 내역에서 진행 상태를 확인해 주세요.",
            "Your order is listed as awaiting shipment. Check your order details for its progress."),
        SHIPPED("확인된 배송 상태는 출고 완료입니다.", "The confirmed shipment status is shipped."),
        IN_TRANSIT("확인된 배송 상태는 배송 중입니다.", "The confirmed shipment status is in transit."),
        DELIVERED("확인된 배송 상태는 배송 완료입니다.", "The confirmed shipment status is delivered."),
        UNAVAILABLE("배송 상태를 확인할 수 없습니다. 마이페이지의 주문 내역을 확인해 주세요.",
            "We could not confirm the shipment status. Please check your order history."),
        DEPENDENCY_FAILURE(null, null);

        private final String korean;
        private final String english;

        Answer(String korean, String english) {
            this.korean = korean;
            this.english = english;
        }

        public String text(ConversationLocale locale) {
            return switch (locale) {
                case KO -> korean;
                case EN -> english;
            };
        }
    }
}
