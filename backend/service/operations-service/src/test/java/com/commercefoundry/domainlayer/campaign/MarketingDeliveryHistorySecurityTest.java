package com.commercefoundry.domainlayer.campaign;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.commercefoundry.security.error.SecurityErrorCode;
import com.commercefoundry.security.principal.MemberRole;
import com.commercefoundry.security.support.SecurityEnvelopeAssertions;
import com.commercefoundry.security.support.TestServiceTokens;
import com.commercefoundry.security.support.TestTokens;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class MarketingDeliveryHistorySecurityTest {

    private static final String ADMIN_HISTORY_PATH = "/api/v1/admin/campaigns/230/deliveries";

    @Autowired private MockMvc mvc;

    @Test
    void anonymousRequestIsRejectedByAdminBoundary() throws Exception {
        SecurityEnvelopeAssertions.assertEnvelope(mvc.perform(get(ADMIN_HISTORY_PATH)).andReturn().getResponse(), SecurityErrorCode.UNAUTHORIZED);
    }

    @Test
    void customerTokenIsRejectedByAdminBoundary() throws Exception {
        String token = TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, MemberRole.CUSTOMER).tokenValue();
        var result = mvc.perform(get(ADMIN_HISTORY_PATH).header("Authorization", "Bearer " + token)).andReturn();
        SecurityEnvelopeAssertions.assertEnvelope(result.getResponse(), SecurityErrorCode.FORBIDDEN);
    }

    /** 매핑이 없을 때의 공통 404 가 아니라 캠페인 조회까지 간 404 다. 있는 캠페인의 결과는 {@code MarketingCampaignDeliveryHistoryPostgresTest} 가 본다. */
    @ParameterizedTest
    @EnumSource(value = MemberRole.class, names = {"ADMIN", "OWNER", "MANAGER", "STAFF"})
    void adminRolesReachTheCampaignLookup(MemberRole role) throws Exception {
        String token = TestTokens.issuer(Instant.now()).issueAccessToken(TestTokens.MEMBER_ID, role).tokenValue();
        mvc.perform(get(ADMIN_HISTORY_PATH).header("Authorization", "Bearer " + token)
                .param("createdFrom", "2026-12-01T00:00:00Z").param("createdTo", "2026-12-31T00:00:00Z"))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.dataHeader.resultCode").value("CAMPAIGN_003"));
    }

    @Test
    void serviceAuthenticationDoesNotExposeHistory() throws Exception {
        String token = TestServiceTokens.bearer("product-service", "operations-service");
        mvc.perform(get("/internal/v1/marketing-delivery-history").header("Authorization", token)).andExpect(status().isNotFound());
    }
}
