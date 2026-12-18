package tz.co.nlolo.lifeplatform.communication;

import tz.co.nlolo.lifeplatform.Application;
import tz.co.nlolo.lifeplatform.MigrationTestSupport;
import tz.co.nlolo.lifeplatform.TenantContext;
import tz.co.nlolo.lifeplatform.communication.api.NotificationApi;
import tz.co.nlolo.lifeplatform.communication.domain.NotificationDispatch;
import tz.co.nlolo.lifeplatform.communication.api.NotificationTemplateView;
import tz.co.nlolo.lifeplatform.communication.domain.NotificationTemplate;
import tz.co.nlolo.lifeplatform.communication.infrastructure.NotificationDispatchRepository;
import tz.co.nlolo.lifeplatform.communication.infrastructure.NotificationTemplateRepository;
import tz.co.nlolo.lifeplatform.party.api.PartyApi;
import tz.co.nlolo.lifeplatform.party.api.PartyView;
import com.github.tomakehurst.wiremock.WireMockServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import tz.co.nlolo.lifeplatform.communication.api.NotificationDispatchView;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static tz.co.nlolo.lifeplatform.communication.NextSmsStubs.NEXTSMS_ACCEPTED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The send path end to end against real Postgres and a real HTTP aggregator: resolve a party's
 * channels, look up and render the seeded template, send, and record what happened.
 *
 * <p>Email is not asserted to leave the process. There is no SMTP server in this test and
 * {@code EmailSenderAdapter} correctly records a FAILED dispatch when it cannot connect — which
 * is itself worth pinning, because it is the same code path a real outage takes. What matters
 * here is that the EMAIL channel is ATTEMPTED and recorded whenever an address is on file;
 * Mailpit proves actual delivery in the e2e.
 */
@Testcontainers
// Live against the LOCAL WireMock below, never the real aggregator: sending defaults off,
// so without this the adapter would refuse and every SENT assertion here would fail.
@SpringBootTest(classes = Application.class, properties = "communication.sms-gateway.live=true")
class NotificationApiIntegrationTest {

    @Container
    static PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16");

    static WireMockServer smsGateway;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("communication.sms-gateway-url", () -> smsGateway.baseUrl());
    }

    @BeforeAll
    static void startEverything() throws Exception {
        smsGateway = new WireMockServer(options().dynamicPort());
        smsGateway.start();
        MigrationTestSupport.applyMigration(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword(),
            "db-migrations/party/V1__create_party_schema.sql",
            "db-migrations/party/V2__individual_person_record.sql",
            "db-migrations/party/V4__registered_by_agent.sql",
            "db-migrations/party/V5__registered_by_name.sql",
            "db-migrations/party/V6__client_reference.sql",
            "db-migrations/party/V7__kyc_decided_by_name.sql", "db-migrations/party/V8__preferred_language.sql",
            "db-migrations/communication/V1__create_communication_schema.sql",
            "db-migrations/communication/V2__template_identity.sql",
            "db-migrations/communication/V3__seed_offer_templates.sql",
            "db-migrations/communication/V4__dispatch_reason_and_policy.sql",
            "db-migrations/communication/V5__dispatch_claimed_status.sql",
            "db-migrations/communication/V6__grants_and_rls.sql",
            "db-migrations/communication/V7__null_safe_rls_and_pending_reminders.sql",
            "db-migrations/communication/V8__platform_default_templates.sql",
            "db-migrations/communication/V15__dispatch_body_and_inbox.sql", "db-migrations/communication/V16__payment_received_quotes_receipt.sql",
            "db-migrations/communication/V17__agent_cash_received_template.sql",
            "db-migrations/communication/V18__not_sent_and_outbox_indexes.sql", "db-migrations/communication/V19__customer_notices.sql", "db-migrations/communication/V20__offer_says_where_to_pay.sql", "db-migrations/communication/V21__agent_cash_names_the_agent.sql", "db-migrations/communication/V22__premium_reminder_template.sql", "db-migrations/communication/V23__maturity_payout_redirected_template.sql", "db-migrations/communication/V24__staff_sign_in_code_template.sql",
            "db-migrations/audit/V1__create_audit_schema.sql",
            "db-migrations/audit/V2__rls_fail_closed.sql",
            "db-migrations/audit/V3__q4_2026_partitions.sql");
    }

    @AfterAll
    static void stopGateway() {
        smsGateway.stop();
    }

    /**
     * The tenant communication/V3 seeds its templates for. Hard-coded in the migration rather
     * than minted per test, so this must match it -- a random tenant here would find no template
     * and every test would pass through the "nothing seeded" branch instead of the real one.
     */
    private static final UUID SEEDED_TENANT = UUID.fromString("11111111-1111-1111-1111-111111111111");

    @Autowired private NotificationApi notificationApi;
    @Autowired private PartyApi partyApi;
    @Autowired private NotificationDispatchRepository dispatchRepository;
    @Autowired private NotificationTemplateRepository templateRepository;

    @BeforeEach
    void acceptEverySms() {
        smsGateway.resetAll();
        smsGateway.stubFor(post(urlPathEqualTo("/api/sms/v1/text/single"))
            .willReturn(okJson(NEXTSMS_ACCEPTED)));
        TenantContext.set(SEEDED_TENANT);
    }

    @AfterEach
    void clearTenant() {
        TenantContext.clear();
    }

    private UUID registerParty(String tag, String phone, String email) {
        TenantContext.set(SEEDED_TENANT);
        PartyView party = partyApi.registerIndividual("Notify Test " + tag, LocalDate.of(1990, 1, 1),
            phone, email, "test-staff");
        return party.partyId();
    }

    private Map<String, String> offerValues() {
        return Map.of("policyNumber", "POL-NOTIFY01", "premium", "TZS 50,000.00", "expiryDate", "2026-10-09");
    }

    /** 2026-11-14, staff sign-in code: the platform's wording, in the language asked for, filled in; nothing recorded. */
    @Test
    void aSystemTemplateIsRenderedInTheLanguageAskedForAndRecordsNothing() {
        long before = dispatchRepository.count();
        org.assertj.core.api.Assertions.assertThat(
                notificationApi.renderSystemTemplate("STAFF_SIGN_IN_CODE", "en", Map.of("code", "123456")))
            .contains("Your Nlolo sign-in code is 123456. It expires in 5 minutes. Never share it.");
        org.assertj.core.api.Assertions.assertThat(
                notificationApi.renderSystemTemplate("STAFF_SIGN_IN_CODE", "sw", Map.of("code", "123456")))
            .hasValueSatisfying(text -> org.assertj.core.api.Assertions.assertThat(text).startsWith("Namba yako")
                .contains("123456"));
        org.assertj.core.api.Assertions.assertThat(
            notificationApi.renderSystemTemplate("STAFF_SIGN_IN_CODE", "en", Map.of())).isEmpty();
        org.assertj.core.api.Assertions.assertThat(
            notificationApi.renderSystemTemplate("NO_SUCH_MESSAGE", "en", Map.of("code", "1"))).isEmpty();
        org.assertj.core.api.Assertions.assertThat(dispatchRepository.count()).isEqualTo(before);
    }

    @Test
    void sendsAnSmsAndRecordsTheDispatch() {
        UUID partyId = registerParty("SMS", "+255713000101", null);

        notificationApi.notify(UUID.randomUUID(), partyId, "POL-NOTIFY01", "OFFER_MADE", offerValues());

        List<NotificationDispatch> rows = dispatchRepository
            .findByTenantIdAndPartyIdOrderByCreatedAtDesc(SEEDED_TENANT, partyId);
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).getChannel()).isEqualTo("SMS");
        assertThat(rows.get(0).getStatus()).isEqualTo("SENT");
        assertThat(rows.get(0).getTemplateKey()).isEqualTo("OFFER_MADE");
        assertThat(rows.get(0).getPolicyNumber()).isEqualTo("POL-NOTIFY01");
        assertThat(rows.get(0).getFailureReason()).isNull();
    }

    // 2026-11-08: the desk's view at any volume -- filtered in the database, summarised, and a failed one sent again.
    @Test
    void aFailedMessageIsFoundSummarisedAndSentAgainAsWordedThen() {
        UUID partyId = registerParty("RESEND", "+255713000188", null);
        smsGateway.resetAll();
        smsGateway.stubFor(post(urlPathEqualTo("/api/sms/v1/text/single")).willReturn(okJson(
            "{\"messages\":[{\"status\":{\"groupName\":\"REJECTED\",\"name\":\"REJECTED_NOT_ENOUGH_CREDITS\"}}]}")));
        notificationApi.notify(UUID.randomUUID(), partyId, "POL-RESEND1", "OFFER_MADE", offerValues());

        var failed = notificationApi.searchDispatches(new NotificationApi.DispatchQuery(null, "pol-resend1", "FAILED",
            "SMS", "OFFER_MADE", 1, 10));
        assertThat(failed).singleElement().satisfies(d -> assertThat(d.body()).contains("POL-NOTIFY01"));
        assertThat(notificationApi.summarise(1).reasons())
            .anySatisfy(r -> assertThat(r.reason()).contains("REJECTED"));

        smsGateway.resetAll();
        smsGateway.stubFor(post(urlPathEqualTo("/api/sms/v1/text/single")).willReturn(okJson(NEXTSMS_ACCEPTED)));
        var again = notificationApi.resend(failed.get(0).dispatchId());
        assertThat(again.status()).isEqualTo("SENT");
        assertThat(again.body()).isEqualTo(failed.get(0).body());
        assertThat(notificationApi.searchDispatches(new NotificationApi.DispatchQuery(partyId, null, null, null, null,
            1, 10))).extracting(NotificationDispatchView::status).containsExactlyInAnyOrder("SENT", "FAILED");
        // A message already sent is not sent twice.
        assertThatThrownBy(() -> notificationApi.resend(again.dispatchId())).isInstanceOf(IllegalArgumentException.class);
    }

    @Autowired private org.springframework.context.ApplicationEventPublisher events;
    @Autowired private org.springframework.transaction.PlatformTransactionManager transactions;

    private void publish(String type, Map<String, Object> payload) {
        TenantContext.set(SEEDED_TENANT);
        new org.springframework.transaction.support.TransactionTemplate(transactions).executeWithoutResult(s ->
            events.publishEvent(tz.co.nlolo.lifeplatform.DomainEventEnvelope.of(type, SEEDED_TENANT, payload)));
        TenantContext.set(SEEDED_TENANT);
    }

    // 2026-11-08, the user: a policy lapsed or reinstated, a claim received or paid -- nobody was told.
    @Test
    void theHolderIsToldOfAReinstatementAndAClaimantOfTheirClaimEvenWhenItIsNotTheHolder() {
        UUID holder = registerParty("HOLDER", "+255713000161", null);
        UUID claimant = registerParty("CLAIMANT", "+255713000162", null);
        String policy = "POL-NOTICE" + (System.nanoTime() % 100);
        // The policy's own events say who holds it; communication remembers.
        publish("policy.PolicyholderChanged", Map.of("policyNumber", policy, "policyholderPartyId", holder));

        publish("policy.PolicyReinstated", Map.of("policyNumber", policy, "reinstatedAt", "2026-11-08"));
        UUID claimId = UUID.randomUUID();   // a UUID, as claims publishes it
        publish("claims.ClaimRegistered", Map.of("claimId", claimId, "policyNumber", policy, "claimantPartyId", claimant,
            "claimType", "DEATH"));
        publish("claims.ClaimSettled", Map.of("claimId", claimId, "policyNumber", policy,
            "settledAmount", Map.of("amount", "2000000.00", "currencyCode", "TZS")));

        assertThat(dispatchRepository.findByTenantIdAndPartyIdOrderByCreatedAtDesc(SEEDED_TENANT, holder))
            .extracting(NotificationDispatch::getTemplateKey).containsExactly("POLICY_REINSTATED");
        assertThat(dispatchRepository.findByTenantIdAndPartyIdOrderByCreatedAtDesc(SEEDED_TENANT, claimant))
            .extracting(NotificationDispatch::getTemplateKey).containsExactlyInAnyOrder("CLAIM_RECEIVED", "CLAIM_PAID");
        assertThat(dispatchRepository.findByTenantIdAndPartyIdOrderByCreatedAtDesc(SEEDED_TENANT, claimant).stream()
            .filter(d -> "CLAIM_PAID".equals(d.getTemplateKey())).findFirst().orElseThrow().getBody())
            .contains("TZS 2,000,000.00").contains(policy);
    }

    /**
     * Education formula cover, Step 4 (user 5a): a benefit paid to the beneficiary after the parent's death is texted to
     * the number it was paid to -- never the dead parent's -- and kept in the policy's history under the holder.
     */
    @Test
    void aBeneficiarysPayoutIsTextedToTheNumberItWasPaidToNotTheHolders() {
        UUID holder = registerParty("PARENT", "+255713000171", null);
        String policy = "POL-BENEF" + (System.nanoTime() % 100);
        publish("policy.PolicyholderChanged", Map.of("policyNumber", policy, "policyholderPartyId", holder));
        smsGateway.resetRequests();

        publish("benefitpayout.PayoutPaid", Map.of("instalmentId", UUID.randomUUID().toString(), "policyNumber", policy,
            "kind", "MATURITY", "paidAmount", Map.of("amount", "27591412.77", "currencyCode", "TZS"),
            "paysBeneficiary", true, "payeeRef", "+255713000172"));

        smsGateway.verify(1, com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor(
            urlPathEqualTo("/api/sms/v1/text/single"))
            .withRequestBody(com.github.tomakehurst.wiremock.client.WireMock.containing("713000172")));
        smsGateway.verify(0, com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor(
            urlPathEqualTo("/api/sms/v1/text/single"))
            .withRequestBody(com.github.tomakehurst.wiremock.client.WireMock.containing("713000171")));
        assertThat(dispatchRepository.findByTenantIdAndPartyIdOrderByCreatedAtDesc(SEEDED_TENANT, holder))
            .singleElement().satisfies(d -> {
                assertThat(d.getTemplateKey()).isEqualTo("BENEFIT_PAID");
                assertThat(d.getBody()).contains("27,591,412.77").contains(policy);
            });
    }

    // 2026-11-08: every message went out in Swahili; the English templates were never used.
    @Test
    void aClientWhoReadsEnglishIsWrittenToInEnglishAndEveryoneElseInSwahili() {
        UUID english = registerParty("EN", "+255713000177", null);
        UUID swahili = registerParty("SW", "+255713000178", null);
        TenantContext.set(SEEDED_TENANT);
        partyApi.setPreferredLanguage(english, "en", "test-staff");
        java.util.function.Function<String, String> template = lang -> notificationApi.listTemplates().stream()
            .filter(t -> "OFFER_MADE".equals(t.templateKey()) && "SMS".equals(t.channel()) && lang.equals(t.language()))
            .findFirst().orElseThrow().bodyTemplate();

        notificationApi.notify(UUID.randomUUID(), english, "POL-NOTIFY01", "OFFER_MADE", offerValues());
        notificationApi.notify(UUID.randomUUID(), swahili, "POL-NOTIFY01", "OFFER_MADE", offerValues());

        assertThat(dispatchRepository.findByTenantIdAndPartyIdOrderByCreatedAtDesc(SEEDED_TENANT, english).get(0).getBody())
            .isEqualTo(tz.co.nlolo.lifeplatform.communication.domain.TemplateRenderer.render(template.apply("en"), offerValues()));
        assertThat(dispatchRepository.findByTenantIdAndPartyIdOrderByCreatedAtDesc(SEEDED_TENANT, swahili).get(0).getBody())
            .isEqualTo(tz.co.nlolo.lifeplatform.communication.domain.TemplateRenderer.render(template.apply("sw"), offerValues()));
        assertThatThrownBy(() -> partyApi.setPreferredLanguage(english, "fr", "test-staff"))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aTestSendGoesToTheNumberGivenWithTheSampleValuesAndLeavesTheOutboxAlone() {
        TenantContext.set(SEEDED_TENANT);
        UUID smsSw = notificationApi.listTemplates().stream()
            .filter(t -> "OFFER_MADE".equals(t.templateKey()) && "SMS".equals(t.channel()) && "sw".equals(t.language()))
            .findFirst().orElseThrow().templateId();
        long before = dispatchRepository.count();

        var result = notificationApi.sendTest(smsSw, "+255713000199", offerValues());

        assertThat(result.outcome()).isEqualTo("SENT");
        assertThat(result.body()).contains("POL-NOTIFY01").doesNotContain("{{");
        assertThat(dispatchRepository.count()).isEqualTo(before);
        assertThatThrownBy(() -> notificationApi.sendTest(smsSw, "+255713000199", Map.of()))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Give every value");
    }

    @Test
    void aPartyWithBothAPhoneAndAnEmailGetsBoth() {
        // Email is additional, not alternative. An address is a second chance at telling somebody
        // their cover has not started, not a reason to skip the channel they actually read.
        UUID partyId = registerParty("BOTH", "+255713000102", "both@example.test");

        notificationApi.notify(UUID.randomUUID(), partyId, "POL-NOTIFY01", "OFFER_MADE", offerValues());

        assertThat(dispatchRepository.findByTenantIdAndPartyIdOrderByCreatedAtDesc(SEEDED_TENANT, partyId))
            .extracting(NotificationDispatch::getChannel)
            .containsExactlyInAnyOrder("SMS", "EMAIL");
    }

    /**
     * The reason {@code processed_event} exists, and the one behaviour that separates this module
     * from every other consumer on the platform. Elsewhere a redelivered event is absorbed
     * silently because the write is idempotent; here a second SMS is a second SMS on somebody's
     * phone.
     */
    @Test
    void aRedeliveredEventSendsNothingASecondTime() {
        UUID partyId = registerParty("DEDUP", "+255713000103", null);
        UUID eventId = UUID.randomUUID();

        notificationApi.notify(eventId, partyId, "POL-NOTIFY01", "OFFER_MADE", offerValues());
        notificationApi.notify(eventId, partyId, "POL-NOTIFY01", "OFFER_MADE", offerValues());

        assertThat(dispatchRepository.findByTenantIdAndPartyIdOrderByCreatedAtDesc(SEEDED_TENANT, partyId))
            .hasSize(1);
        // Belt and braces on the thing that actually reaches a customer: one HTTP call, not two.
        smsGateway.verify(1, com.github.tomakehurst.wiremock.client.WireMock
            .postRequestedFor(urlPathEqualTo("/api/sms/v1/text/single")));
    }

    @Test
    void aDifferentEventForTheSamePartySendsAgain() {
        // The negative half of dedup: the key is the EVENT, not the party or the message. An
        // offer made and later expiring are two things the customer must hear about.
        UUID partyId = registerParty("TWICE", "+255713000104", null);

        notificationApi.notify(UUID.randomUUID(), partyId, "POL-NOTIFY01", "OFFER_MADE", offerValues());
        notificationApi.notify(UUID.randomUUID(), partyId, "POL-NOTIFY01", "OFFER_EXPIRED",
            Map.of("policyNumber", "POL-NOTIFY01"));

        assertThat(dispatchRepository.findByTenantIdAndPartyIdOrderByCreatedAtDesc(SEEDED_TENANT, partyId))
            .hasSize(2);
    }

    /**
     * Both contact fields are optional on a party ({@code ContactInfo} constrains their formats
     * but requires neither), so "nobody to tell" is a real state rather than bad data. It is
     * recorded, because an unreachable customer is something the desk has to chase and silence
     * would hide it completely.
     */
    @Test
    void aPartyWithNoPhoneAndNoEmailGetsAFailedDispatchNamingWhy() {
        UUID partyId = registerParty("UNREACHABLE", null, null);

        notificationApi.notify(UUID.randomUUID(), partyId, "POL-NOTIFY01", "OFFER_MADE", offerValues());

        List<NotificationDispatch> rows = dispatchRepository
            .findByTenantIdAndPartyIdOrderByCreatedAtDesc(SEEDED_TENANT, partyId);
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).getStatus()).isEqualTo("FAILED");
        assertThat(rows.get(0).getFailureReason()).contains("No phone number or email address");
    }

    @Test
    void aMissingPlaceholderIsAFailedDispatchAndNotAHalfRenderedMessage() {
        UUID partyId = registerParty("HOLE", "+255713000105", null);

        // OFFER_MADE declares premium and expiryDate; this supplies neither.
        notificationApi.notify(UUID.randomUUID(), partyId, "POL-NOTIFY01", "OFFER_MADE",
            Map.of("policyNumber", "POL-NOTIFY01"));

        List<NotificationDispatch> rows = dispatchRepository
            .findByTenantIdAndPartyIdOrderByCreatedAtDesc(SEEDED_TENANT, partyId);
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).getStatus()).isEqualTo("FAILED");
        assertThat(rows.get(0).getFailureReason()).contains("premium").contains("expiryDate");
        // Nothing left the platform. A message with a visible {{hole}} is worse than none.
        smsGateway.verify(0, com.github.tomakehurst.wiremock.client.WireMock
            .postRequestedFor(urlPathEqualTo("/api/sms/v1/text/single")));
    }

    @Test
    void anUnseededTemplateIsAFailedDispatchNamingTheLookupThatMissed() {
        UUID partyId = registerParty("NOTEMPLATE", "+255713000106", null);

        notificationApi.notify(UUID.randomUUID(), partyId, "POL-NOTIFY01", "NO_SUCH_TEMPLATE", Map.of());

        List<NotificationDispatch> rows = dispatchRepository
            .findByTenantIdAndPartyIdOrderByCreatedAtDesc(SEEDED_TENANT, partyId);
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).getStatus()).isEqualTo("FAILED");
        assertThat(rows.get(0).getFailureReason()).contains("NO_SUCH_TEMPLATE");
    }

    /**
     * A tenant nobody has provisioned can still tell its customers things.
     *
     * <p>This is the production blocker the platform-default set exists for. Templates were
     * seeded against one hardcoded tenant, so pointing the platform at any other uuid meant every
     * notification recorded FAILED with "no template seeded" — the offer flow running silently
     * uncommunicative, which is the exact failure the whole project exists to prevent. It would
     * have shipped, because every test used the one seeded tenant.
     */
    @Test
    void aTenantWithNoTemplatesOfItsOwnFallsBackToThePlatformDefaults() {
        UUID freshTenant = UUID.randomUUID();
        TenantContext.set(freshTenant);
        PartyView party = partyApi.registerIndividual("Fresh Tenant Customer", LocalDate.of(1990, 1, 1),
            "+255713000201", null, "test-staff");

        notificationApi.notify(UUID.randomUUID(), party.partyId(), "POL-FRESH01", "OFFER_MADE", offerValues());

        List<NotificationDispatch> rows = dispatchRepository
            .findByTenantIdAndPartyIdOrderByCreatedAtDesc(freshTenant, party.partyId());
        assertThat(rows).singleElement().satisfies(dispatch -> {
            assertThat(dispatch.getStatus())
                .as("a brand-new tenant must be able to send on day one, not after somebody runs SQL")
                .isEqualTo("SENT");
            assertThat(dispatch.getFailureReason()).isNull();
        });
    }

    @Test
    void aTenantSeesTheDefaultsInItsTemplateListWithoutOwningAnyRow() {
        TenantContext.set(UUID.randomUUID());

        assertThat(notificationApi.listTemplates())
            .as("the console must show what this tenant's customers would actually receive")
            // V8 four messages, V17 agent cash SMS, V21 its email, V19 nine notices, V22 the premium reminder,
            // V23 maturity payout redirected, V24 the staff sign-in code (SMS only)
            .hasSize(16 + 2 + 2 + 36 + 4 + 4 + 2);
    }

    /**
     * Editing a default must not rewrite what every other tenant receives.
     *
     * <p>Copy-on-write, not update-in-place. Without it, one tenant correcting a typo would
     * change the wording sent by every other tenant on the platform — a cross-tenant write
     * wearing an edit's clothes, and the worst thing this table could permit.
     */
    @Test
    void rewordingADefaultCreatesATenantOverrideAndLeavesEveryoneElseAlone() {
        UUID tenantA = UUID.randomUUID();
        UUID tenantB = UUID.randomUUID();

        TenantContext.set(tenantA);
        NotificationTemplateView beforeEdit = notificationApi.listTemplates().stream()
            .filter(t -> "COVER_STARTED".equals(t.templateKey()) && "SMS".equals(t.channel())
                && "sw".equals(t.language()))
            .findFirst().orElseThrow();
        notificationApi.rewordTemplate(beforeEdit.templateId(), "Bima {{policyNumber}} imeanza. Tenant A.");

        // Tenant A sees its own wording...
        TenantContext.set(tenantA);
        assertThat(notificationApi.listTemplates()).filteredOn(t ->
                "COVER_STARTED".equals(t.templateKey()) && "SMS".equals(t.channel()) && "sw".equals(t.language()))
            .singleElement()
            .satisfies(t -> assertThat(t.bodyTemplate()).contains("Tenant A"));

        // ...and tenant B is untouched.
        TenantContext.set(tenantB);
        assertThat(notificationApi.listTemplates()).filteredOn(t ->
                "COVER_STARTED".equals(t.templateKey()) && "SMS".equals(t.channel()) && "sw".equals(t.language()))
            .singleElement()
            .satisfies(t -> assertThat(t.bodyTemplate()).doesNotContain("Tenant A"));
    }

    @Test
    void everyMessageChannelAndLanguageHasAPlatformDefault() {
        // Two regression guards in one, both for faults that would have shipped silently.
        //
        // communication/V2: template_key was the sole primary key, so exactly ONE of these sixteen
        // rows could have existed -- an insert error at deploy time, invisible to any send-path
        // test.
        //
        // communication/V8: the sixteen now live under the nil uuid rather than one hardcoded
        // tenant, which is what lets a tenant nobody has provisioned send anything at all. Asserted
        // against PLATFORM_DEFAULT_TENANT directly, so a future change that moves them back under a
        // real tenant fails here rather than in production.
        for (String key : List.of("OFFER_MADE", "OFFER_CLOSING", "COVER_STARTED", "OFFER_EXPIRED",
                "POLICY_LAPSED", "POLICY_REINSTATED", "CLAIM_RECEIVED", "CLAIM_APPROVED", "CLAIM_DECLINED", "CLAIM_PAID",
                "SURRENDER_PAID", "LOAN_PAID_OUT", "BENEFIT_PAID", "PREMIUM_REMINDER", "MATURITY_PAYOUT_REDIRECTED")) {
            for (String channel : List.of("SMS", "EMAIL")) {
                for (String language : List.of("sw", "en")) {
                    assertThat(templateRepository.findByTenantIdAndTemplateKeyAndChannelAndLanguage(
                        PLATFORM_DEFAULT_TENANT, key, channel, language))
                        .as("%s/%s/%s must have a platform default", key, channel, language)
                        .isPresent();
                }
            }
        }
        assertThat(templateRepository.findByTenantIdInOrderByTemplateKeyAscChannelAscLanguageAsc(
                List.of(PLATFORM_DEFAULT_TENANT)))
            .extracting(NotificationTemplate::getTemplateKey)
            // V8 four messages, V17 agent cash SMS, V21 its email, V19 nine notices, V22 the premium reminder,
            // V23 maturity payout redirected, V24 the staff sign-in code (SMS only)
            .hasSize(16 + 2 + 2 + 36 + 4 + 4 + 2);
        for (String language : List.of("sw", "en")) {
            assertThat(templateRepository.findByTenantIdAndTemplateKeyAndChannelAndLanguage(
                PLATFORM_DEFAULT_TENANT, "STAFF_SIGN_IN_CODE", "SMS", language)).isPresent();
        }
    }

    /** The nil uuid, mirroring NotificationApiImpl's own constant. */
    private static final UUID PLATFORM_DEFAULT_TENANT = new UUID(0L, 0L);
}
