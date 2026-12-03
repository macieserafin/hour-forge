-- Discard transient credentials and pending mail as part of the restore transaction.
-- Older snapshots may predate some of these tables.
DO $$
DECLARE
    target_table text;
BEGIN
    FOREACH target_table IN ARRAY ARRAY[
        'spring_session_attributes', 'spring_session', 'email_tokens',
        'oauth_states', 'known_devices', 'outgoing_emails'
    ] LOOP
        IF to_regclass(format('public.%I', target_table)) IS NOT NULL THEN
            EXECUTE format('DELETE FROM public.%I', target_table);
        END IF;
    END LOOP;

    IF to_regclass('public.team_invites') IS NOT NULL THEN
        IF EXISTS (
            SELECT 1 FROM information_schema.columns
            WHERE table_schema = 'public' AND table_name = 'team_invites' AND column_name = 'revoked_at'
        ) THEN
            UPDATE public.team_invites SET revoked_at = CURRENT_TIMESTAMP WHERE revoked_at IS NULL;
        ELSE
            DELETE FROM public.team_invites;
        END IF;
    END IF;
END
$$;
