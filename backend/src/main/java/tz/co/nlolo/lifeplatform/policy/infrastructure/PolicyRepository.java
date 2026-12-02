package tz.co.nlolo.lifeplatform.policy.infrastructure;

import tz.co.nlolo.lifeplatform.policy.domain.Policy;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PolicyRepository extends JpaRepository<Policy, String> {
    Optional<Policy> findByPolicyNumberAndTenantId(String policyNumber, UUID tenantId);

    /**
     * The policy issued from a given underwriting case, if any.
     *
     * <p>There was no finder on this column at all, which is why nothing could answer "has this
     * case already been issued?" -- the question whose absence let one application become two
     * contracts. {@code ux_policy_underwriting_case} guarantees at most one row comes back.
     *
     * <p>Tenant-scoped rather than leaning on row-level security alone, matching every other
     * finder here: this one gates whether a contract may be issued.
     */
    Optional<Policy> findByTenantIdAndUnderwritingCaseId(UUID tenantId, UUID underwritingCaseId);
    Page<Policy> findByTenantIdAndPolicyholderPartyId(UUID tenantId, UUID policyholderPartyId, Pageable pageable);
    Page<Policy> findByTenantIdAndStatus(UUID tenantId, String status, Pageable pageable);
    Page<Policy> findByTenantId(UUID tenantId, Pageable pageable);

    /**
     * The maturities register: policies still in force maturing inside a window.
     *
     * <p>The tenant is named rather than left to RLS, like every other finder here -- RLS is the
     * backstop, not the only guard, and this one is read by finance to plan real cash.
     */
    Page<Policy> findByTenantIdAndMaturityDateBetweenAndStatusIn(UUID tenantId, LocalDate from, LocalDate to,
                                                                 Collection<String> statuses, Pageable pageable);
    Page<Policy> findByTenantIdAndPolicyholderPartyIdAndStatus(UUID tenantId, UUID policyholderPartyId, String status, Pageable pageable);

    /**
     * The agents-realm-scoping counterpart to the four hand-rolled combinations above --
     * {@code agentOfRecordIds} is a THIRD optional dimension (policyholderPartyId x status x
     * agent scope), and branching that combinatorially would mean eight derived-query methods
     * for what one null-safe JPQL predicate expresses directly. {@code agentOfRecordIds} being
     * {@code null} means "no agent filter" (staff/customer callers); a caller-supplied set (an
     * agent's resolved hierarchy team, see {@code DistributionApi.resolveAgentTeam}) restricts
     * the result to policies sold by, or attributed to, someone in that team.
     *
     * <p><b>{@code relatedPartyId} is a THREE-WAY match and is not the same filter as
     * {@code policyholderPartyId}.</b> It asks "which policies is this person connected to in
     * any capacity the platform records" -- as the owner, as the life assured, or as a named
     * beneficiary -- and it exists because the claims desk needs exactly that question. A
     * claimant is very often NOT the policyholder: on a death claim the life assured is the
     * deceased and the claimant is usually a beneficiary, so filtering by
     * {@code policyholderPartyId} would return nothing for the commonest claim there is.
     *
     * <p>The two filters AND together rather than merging, deliberately. A customer-realm caller
     * is force-scoped through {@code policyholderPartyId} ({@code PolicyController.searchPolicies}),
     * and that scoping must keep meaning exactly what it means today -- so a widening
     * interpretation of {@code relatedPartyId} must never be able to reach past it.
     *
     * <p>The beneficiary leg matches only {@code active = true} rows, matching what
     * {@code PolicyApiImpl.toView} actually returns: a beneficiary who has since been replaced
     * is not a person to offer a claim form to.
     */
    @Query("SELECT p FROM Policy p WHERE p.tenantId = :tenantId "
        + "AND (:policyholderPartyId IS NULL OR p.policyholderPartyId = :policyholderPartyId) "
        + "AND (:relatedPartyId IS NULL "
        + "     OR p.policyholderPartyId = :relatedPartyId "
        + "     OR p.lifeAssuredPartyId = :relatedPartyId "
        + "     OR EXISTS (SELECT 1 FROM Beneficiary b WHERE b.tenantId = p.tenantId "
        + "                AND b.policyNumber = p.policyNumber AND b.partyId = :relatedPartyId "
        + "                AND b.active = true)) "
        + "AND (:status IS NULL OR p.status = :status) "
        + "AND (:agentOfRecordIds IS NULL OR p.agentOfRecordId IN :agentOfRecordIds) "
        + "AND (:productId IS NULL OR p.productId = :productId) "
        + "AND (:productCategory IS NULL OR p.productCategory = :productCategory) "
        + "AND (:q IS NULL OR LOWER(p.policyNumber) LIKE LOWER(CONCAT('%', CAST(:q AS string), '%')))")
    Page<Policy> search(@Param("tenantId") UUID tenantId,
                         @Param("policyholderPartyId") UUID policyholderPartyId,
                         @Param("relatedPartyId") UUID relatedPartyId,
                         @Param("status") String status,
                         @Param("agentOfRecordIds") Collection<UUID> agentOfRecordIds,
                         @Param("productId") UUID productId,
                         @Param("productCategory") String productCategory,
                         @Param("q") String q,
                         Pageable pageable);

    /**
     * Offers waiting for their first premium, issued on a day in {@code [issuedFrom, issuedTo]}, sold by one of these
     * agents (2026-11-03): the bell's offers about to close.
     */
    @Query("SELECT p FROM Policy p WHERE p.tenantId = :tenantId AND p.status = 'PROPOSED' "
        + "AND p.issueDate >= :issuedFrom AND p.issueDate <= :issuedTo AND p.agentOfRecordId IN :agentOfRecordIds "
        + "ORDER BY p.issueDate, p.policyNumber")
    List<Policy> findOffersIssuedBetween(@Param("tenantId") UUID tenantId,
                                         @Param("issuedFrom") LocalDate issuedFrom,
                                         @Param("issuedTo") LocalDate issuedTo,
                                         @Param("agentOfRecordIds") Collection<UUID> agentOfRecordIds);

    /** Every policy a client holds, light (the client Premiums tab, 2026-11-12). */
    @Query("SELECT new tz.co.nlolo.lifeplatform.policy.api.HeldPolicy(p.policyNumber, p.productId, p.premiumFrequency) "
        + "FROM Policy p WHERE p.tenantId = :tenantId AND p.policyholderPartyId = :partyId ORDER BY p.policyNumber")
    List<tz.co.nlolo.lifeplatform.policy.api.HeldPolicy> findHeldBy(@Param("tenantId") UUID tenantId,
                                                                    @Param("partyId") UUID partyId);

    /** Backs {@code claims}' product filter: claims carries no product of its own, so it filters
     *  on the numbers of the policies sold under that product or category. */
    @Query("SELECT p.policyNumber FROM Policy p WHERE p.tenantId = :tenantId "
        + "AND (:productId IS NULL OR p.productId = :productId) "
        + "AND (:productCategory IS NULL OR p.productCategory = :productCategory)")
    List<String> findPolicyNumbersByProduct(@Param("tenantId") UUID tenantId,
                                            @Param("productId") UUID productId,
                                            @Param("productCategory") String productCategory);

    /** Which of these policies are still offers (PROPOSED): billing's receivables ageing, one query not one per policy. */
    @Query("SELECT p.policyNumber FROM Policy p WHERE p.tenantId = :tenantId AND p.status = 'PROPOSED' "
        + "AND p.policyNumber IN :policyNumbers")
    List<String> findOffersAmong(@Param("tenantId") UUID tenantId,
                                 @Param("policyNumbers") Collection<String> policyNumbers);

    /** Backs {@code claims}' own agent-team scoping (claims has no agentOfRecordId of its own --
     *  it joins through the policy it was filed against). A bare list, not paginated: this feeds
     *  an {@code IN (...)} filter on {@code claims.policyNumber}, not a response body. */
    @Query("SELECT p.policyNumber FROM Policy p WHERE p.tenantId = :tenantId AND p.agentOfRecordId IN :agentOfRecordIds")
    List<String> findPolicyNumbersByTenantIdAndAgentOfRecordIdIn(@Param("tenantId") UUID tenantId,
                                                                  @Param("agentOfRecordIds") Collection<UUID> agentOfRecordIds);

    /**
     * Termed policies past their maturity date that carry no maturity benefit, across every
     * tenant, for {@code CoverExpiryDrain}.
     *
     * <p>Through {@code policy.policies_due_to_expire()} rather than a derived query, for the same
     * reason {@code communication.pending_reminders()} exists: the drain runs on a schedule with
     * no request and no ambient tenant, so an ordinary tenant-scoped query returns nothing. The
     * function is SECURITY DEFINER and returns ONLY {@code [policy_number, tenant_id]} -- no party,
     * no money -- and the drain sets the tenant per row and reads the rest under RLS.
     *
     * @return rows of {@code [policy_number, tenant_id]}.
     */
    @Query(value = "SELECT policy_number, tenant_id FROM policy.policies_due_to_expire()",
        nativeQuery = true)
    List<Object[]> findDueToExpireAcrossTenants();
}
