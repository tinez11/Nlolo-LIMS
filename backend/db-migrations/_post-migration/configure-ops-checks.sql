-- What the platform needs installed OUTSIDE its numbered migrations, and whether it is.
--
-- The backend connects as app_role, which cannot read cron.job (pg_cron shows each role only its
-- own jobs, and these belong to the superuser that installed them) nor partman.part_config. So
-- it could not tell a database with every sweep installed from one with none -- and for months
-- that was exactly the situation: commission never closed, loans never accrued interest, and the
-- monthly ledgers had partitions only to September 2026, while nothing anywhere failed.
--
-- This SECURITY DEFINER function answers one question for the backend's health check: is each
-- expected job scheduled, and is each partitioned table under pg_partman's maintenance?
--
-- THE LIST BELOW MUST MATCH WHAT scripts/configure-db.sh INSTALLS. Add a job there, add it here.
--
-- Applied LAST by scripts/configure-db.sh, after everything it checks. Idempotent.

CREATE SCHEMA IF NOT EXISTS ops;

CREATE OR REPLACE FUNCTION ops.platform_readiness()
RETURNS TABLE (item text, present boolean)
LANGUAGE sql
SECURITY DEFINER
SET search_path = pg_catalog, public
AS $$
    SELECT 'job ' || j, EXISTS (SELECT 1 FROM cron.job WHERE jobname = j)
    FROM unnest(ARRAY[
        'billing-sweep',
        'commission-close',
        'offer-expiry-sweep',
        'offer-reminder-sweep',
        'loan-interest-accrual',
        'pg-partman-maintenance']) AS j
    UNION ALL
    SELECT 'partitions ' || t, EXISTS (SELECT 1 FROM partman.part_config WHERE parent_table = t)
    FROM unnest(ARRAY[
        'policyloan.loan_transaction',
        'payment.payment_transaction',
        'payment.disbursement_instruction',
        'finaccounting.gl_posting',
        'audit.audit_log',
        'billing.premium_invoice']) AS t
$$;

REVOKE ALL ON FUNCTION ops.platform_readiness() FROM PUBLIC;
GRANT USAGE ON SCHEMA ops TO app_role;
GRANT EXECUTE ON FUNCTION ops.platform_readiness() TO app_role;

-- Whether each scheduled job actually RUNS, not only whether it is scheduled (2026-12-19, the report review: on dev the
-- nightly jobs had never run once, and platform_readiness() was content because they were all listed). One row per
-- active job with a problem, none when all is well -- read by the server watcher (deploy/server/watch.sh check_jobs):
--   * its last finished run failed (the first line of pg_cron's message, cut short for a text), or
--   * no successful run within its window: an hour for a */N-minute job, 26 hours for a daily one.
-- A database up for less than the window says nothing of lateness: a restart is not a missed run, and every sweep
-- catches up on the next run what a missed one would have done.
CREATE OR REPLACE FUNCTION ops.job_problems()
RETURNS TABLE (job text, problem text)
LANGUAGE sql
SECURITY DEFINER
SET search_path = pg_catalog, public
AS $$
    WITH jobs AS (
        SELECT jobid, jobname::text AS jobname,
               CASE WHEN schedule LIKE '*/%' THEN interval '1 hour' ELSE interval '26 hours' END AS run_window
          FROM cron.job
         WHERE active),
    last_run AS (
        SELECT DISTINCT ON (jobid) jobid, status, return_message
          FROM cron.job_run_details
         WHERE status IN ('succeeded', 'failed')
         ORDER BY jobid, start_time DESC),
    last_ok AS (
        SELECT jobid, max(start_time) AS at
          FROM cron.job_run_details
         WHERE status = 'succeeded'
         GROUP BY jobid),
    judged AS (
        SELECT j.jobname,
               CASE
                 WHEN l.status = 'failed' THEN
                   'failed: ' || left(split_part(coalesce(l.return_message, 'no message'), E'\n', 1), 60)
                 WHEN coalesce(o.at, '-infinity'::timestamptz) < now() - j.run_window
                      AND pg_postmaster_start_time() < now() - j.run_window THEN
                   'not run since ' || coalesce(to_char(o.at AT TIME ZONE 'Africa/Dar_es_Salaam', 'DD Mon HH24:MI'),
                                                'it was installed')
               END AS problem
          FROM jobs j
          LEFT JOIN last_run l USING (jobid)
          LEFT JOIN last_ok o USING (jobid))
    SELECT jobname, problem FROM judged WHERE problem IS NOT NULL ORDER BY jobname
$$;

REVOKE ALL ON FUNCTION ops.job_problems() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION ops.job_problems() TO app_role;
