--
-- PostgreSQL database dump
--


-- Dumped from database version 18.7 (Homebrew)
-- Dumped by pg_dump version 18.7 (Homebrew)

SET statement_timeout = 0;
SET lock_timeout = 0;
SET idle_in_transaction_session_timeout = 0;
SET client_encoding = 'UTF8';
SET standard_conforming_strings = on;
SELECT pg_catalog.set_config('search_path', '', false);
SET check_function_bodies = false;
SET xmloption = content;
SET client_min_messages = warning;
SET row_security = off;

--
-- Name: pg_trgm; Type: EXTENSION; Schema: -; Owner: -
--

CREATE EXTENSION IF NOT EXISTS pg_trgm WITH SCHEMA public;


--
-- Name: EXTENSION pg_trgm; Type: COMMENT; Schema: -; Owner: -
--

COMMENT ON EXTENSION pg_trgm IS 'text similarity measurement and index searching based on trigrams';


--
-- Name: mark_blobs_of_deleted_assets(); Type: FUNCTION; Schema: public; Owner: -
--

CREATE FUNCTION public.mark_blobs_of_deleted_assets() RETURNS trigger
    LANGUAGE plpgsql
    AS $$
BEGIN
    INSERT INTO blob_deletions (blob_ref, size)
    SELECT blob_ref, MAX(size)
    FROM deleted_assets
    WHERE blob_ref IS NOT NULL
    GROUP BY blob_ref
    ORDER BY blob_ref
    ON CONFLICT (blob_ref) DO UPDATE SET marked_at = EXCLUDED.marked_at;
    RETURN NULL;
END
$$;


--
-- Name: mark_replaced_blob(); Type: FUNCTION; Schema: public; Owner: -
--

CREATE FUNCTION public.mark_replaced_blob() RETURNS trigger
    LANGUAGE plpgsql
    AS $$
BEGIN
    INSERT INTO blob_deletions (blob_ref, size)
    VALUES (OLD.blob_ref, OLD.size)
    ON CONFLICT (blob_ref) DO UPDATE SET marked_at = EXCLUDED.marked_at;
    RETURN NULL;
END
$$;


SET default_tablespace = '';

SET default_table_access_method = heap;

--
-- Name: advisory; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.advisory (
    id character varying(100) NOT NULL,
    source character varying(30) NOT NULL,
    summary text,
    severity character varying(20),
    cvss_score double precision,
    cvss_vector character varying(200),
    published timestamp with time zone,
    modified timestamp with time zone,
    withdrawn_at timestamp with time zone,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL
);


--
-- Name: advisory_affected; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.advisory_affected (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    advisory_id character varying(100) NOT NULL,
    purl_type character varying(50) NOT NULL,
    purl_namespace character varying(500),
    purl_name character varying(500) NOT NULL,
    version_range character varying(1000),
    introduced character varying(200),
    fixed character varying(200),
    last_affected character varying(200)
);


--
-- Name: advisory_sync_state; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.advisory_sync_state (
    source character varying(30) NOT NULL,
    status character varying(20) DEFAULT 'IDLE'::character varying NOT NULL,
    cursor character varying(500),
    last_success_at timestamp with time zone,
    error_message text,
    updated_at timestamp with time zone DEFAULT now() NOT NULL
);


--
-- Name: anonymous_access_settings; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.anonymous_access_settings (
    id integer DEFAULT 1 NOT NULL,
    enabled boolean DEFAULT true NOT NULL,
    user_id character varying(200) DEFAULT 'anonymous'::character varying NOT NULL,
    realm_name character varying(200) DEFAULT 'NexusAuthorizingRealm'::character varying NOT NULL,
    CONSTRAINT anonymous_access_settings_id_check CHECK ((id = 1))
);


--
-- Name: assets; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.assets (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    repository_id uuid NOT NULL,
    component_id uuid,
    format character varying(50) NOT NULL,
    path character varying(2048) NOT NULL,
    blob_ref character varying(500),
    content_type character varying(200),
    size bigint,
    checksum_md5 character varying(32),
    checksum_sha1 character varying(40),
    checksum_sha256 character varying(64),
    checksum_sha512 character varying(128),
    generated boolean DEFAULT false NOT NULL,
    last_downloaded timestamp with time zone,
    last_modified timestamp with time zone DEFAULT now() NOT NULL,
    created_by character varying(200),
    created_by_ip character varying(45),
    attributes jsonb DEFAULT '{}'::jsonb NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL
);


--
-- Name: audit_log; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.audit_log (
    id bigint NOT NULL,
    "timestamp" timestamp with time zone DEFAULT now() NOT NULL,
    user_id character varying(200),
    action character varying(20) NOT NULL,
    repository character varying(200) NOT NULL,
    path character varying(2048),
    source_url character varying(2048),
    size bigint,
    ip_address character varying(45),
    format character varying(50),
    duration_ms bigint
);


--
-- Name: audit_log_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

CREATE SEQUENCE public.audit_log_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


--
-- Name: audit_log_id_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: -
--

ALTER SEQUENCE public.audit_log_id_seq OWNED BY public.audit_log.id;


--
-- Name: blob_deletions; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.blob_deletions (
    blob_ref character varying(500) NOT NULL,
    size bigint,
    marked_at timestamp with time zone DEFAULT now() NOT NULL
);


--
-- Name: blob_store_checks; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.blob_store_checks (
    blob_store_name character varying(200) NOT NULL,
    checked_at timestamp with time zone NOT NULL,
    report jsonb NOT NULL
);


--
-- Name: blob_stores; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.blob_stores (
    name character varying(200) NOT NULL,
    type character varying(50) NOT NULL,
    config jsonb DEFAULT '{}'::jsonb NOT NULL,
    state character varying(50) DEFAULT 'STARTED'::character varying NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL
);


--
-- Name: cleanup_policies; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.cleanup_policies (
    name character varying(200) NOT NULL,
    format character varying(50),
    notes text,
    criteria jsonb DEFAULT '{}'::jsonb NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL
);


--
-- Name: components; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.components (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    repository_id uuid NOT NULL,
    format character varying(50) NOT NULL,
    namespace character varying(500),
    name character varying(500) NOT NULL,
    version character varying(200) NOT NULL,
    attributes jsonb DEFAULT '{}'::jsonb NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL
);


--
-- Name: cve_affected_products; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.cve_affected_products (
    id bigint NOT NULL,
    cve_id character varying(30) NOT NULL,
    vendor character varying(200),
    product character varying(200) NOT NULL,
    version_exact character varying(200),
    version_start_including character varying(200),
    version_start_excluding character varying(200),
    version_end_including character varying(200),
    version_end_excluding character varying(200)
);


--
-- Name: cve_affected_products_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

CREATE SEQUENCE public.cve_affected_products_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


--
-- Name: cve_affected_products_id_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: -
--

ALTER SEQUENCE public.cve_affected_products_id_seq OWNED BY public.cve_affected_products.id;


--
-- Name: cve_entries; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.cve_entries (
    cve_id character varying(30) NOT NULL,
    published timestamp with time zone NOT NULL,
    last_modified timestamp with time zone NOT NULL,
    cvss_score double precision DEFAULT 0 NOT NULL,
    cvss_version character varying(10),
    severity character varying(20),
    description text
);


--
-- Name: directory_roles; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.directory_roles (
    user_id character varying(200) NOT NULL,
    role_id character varying(200) NOT NULL,
    confirmed boolean NOT NULL
);


--
-- Name: firewall_component_facts; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.firewall_component_facts (
    purl character varying(1000) NOT NULL,
    purl_type character varying(50) NOT NULL,
    state character varying(20) DEFAULT 'UNKNOWN'::character varying NOT NULL,
    published_at timestamp with time zone,
    declared_licenses text[] DEFAULT '{}'::text[] NOT NULL,
    license_source character varying(20),
    source character varying(40),
    fetched_at timestamp with time zone,
    attempts integer DEFAULT 0 NOT NULL,
    error_message character varying(1000),
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT firewall_component_facts_license_source_check CHECK (((license_source IS NULL) OR ((license_source)::text = ANY ((ARRAY['PACKAGE_METADATA'::character varying, 'UPSTREAM_REGISTRY'::character varying])::text[])))),
    CONSTRAINT firewall_component_facts_state_check CHECK (((state)::text = ANY ((ARRAY['UNKNOWN'::character varying, 'PENDING'::character varying, 'RESOLVED'::character varying, 'UNAVAILABLE'::character varying])::text[])))
);


--
-- Name: firewall_enforcement_settings; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.firewall_enforcement_settings (
    id integer DEFAULT 1 NOT NULL,
    configured boolean DEFAULT false NOT NULL,
    enabled boolean DEFAULT false NOT NULL,
    enforcing_since timestamp with time zone,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_by character varying(200),
    CONSTRAINT firewall_enforcement_settings_id_check CHECK ((id = 1))
);


--
-- Name: firewall_exemption; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.firewall_exemption (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    component_key character varying(1000) NOT NULL,
    key_kind character varying(20) DEFAULT 'PURL'::character varying NOT NULL,
    scope_type character varying(20) DEFAULT 'VERSION'::character varying NOT NULL,
    repository_id uuid,
    rule_type character varying(40),
    advisory_ids text[] DEFAULT '{}'::text[] NOT NULL,
    state character varying(20) DEFAULT 'REQUESTED'::character varying NOT NULL,
    expires_at timestamp with time zone,
    expiry_notified_at timestamp with time zone,
    justification character varying(2000) NOT NULL,
    requested_by character varying(200) NOT NULL,
    requested_at timestamp with time zone DEFAULT now() NOT NULL,
    approved_by character varying(200),
    approved_at timestamp with time zone,
    decision_note character varying(1000),
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT firewall_exemption_approved_has_approver CHECK ((((state)::text <> 'APPROVED'::text) OR (approved_by IS NOT NULL))),
    CONSTRAINT firewall_exemption_key_kind_check CHECK (((key_kind)::text = ANY ((ARRAY['PURL'::character varying, 'LEGACY_COORDINATE'::character varying])::text[]))),
    CONSTRAINT firewall_exemption_scope_check CHECK (((scope_type)::text = ANY ((ARRAY['VERSION'::character varying, 'COMPONENT'::character varying])::text[]))),
    CONSTRAINT firewall_exemption_state_check CHECK (((state)::text = ANY ((ARRAY['REQUESTED'::character varying, 'APPROVED'::character varying, 'REJECTED'::character varying, 'EXPIRED'::character varying, 'REVOKED'::character varying])::text[])))
);


--
-- Name: firewall_policy; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.firewall_policy (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    name character varying(200) NOT NULL,
    description character varying(1000),
    is_default boolean DEFAULT false NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    created_by character varying(200)
);


--
-- Name: firewall_policy_rule; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.firewall_policy_rule (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    policy_id uuid NOT NULL,
    rule_type character varying(40) NOT NULL,
    action character varying(10) DEFAULT 'WARN'::character varying NOT NULL,
    config jsonb DEFAULT '{}'::jsonb NOT NULL,
    enabled boolean DEFAULT true NOT NULL,
    CONSTRAINT firewall_policy_rule_action_check CHECK (((action)::text = ANY ((ARRAY['WARN'::character varying, 'BLOCK'::character varying])::text[])))
);


--
-- Name: firewall_quarantine; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.firewall_quarantine (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    repository_id uuid NOT NULL,
    repository_name character varying(200) NOT NULL,
    component_key character varying(1000) NOT NULL,
    component_id uuid,
    path character varying(2048),
    asset_sha256 character varying(64),
    state character varying(20) DEFAULT 'QUARANTINED'::character varying NOT NULL,
    reason_code character varying(40) NOT NULL,
    resolution character varying(40),
    policy_id uuid,
    evaluation jsonb DEFAULT '{}'::jsonb NOT NULL,
    first_seen timestamp with time zone DEFAULT now() NOT NULL,
    last_seen timestamp with time zone DEFAULT now() NOT NULL,
    hit_count bigint DEFAULT 1 NOT NULL,
    last_evaluated_at timestamp with time zone,
    next_evaluation_at timestamp with time zone,
    decided_at timestamp with time zone,
    decided_by character varying(200),
    decision_reason character varying(1000),
    exemption_id uuid,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT firewall_quarantine_decided_is_complete CHECK ((((state)::text = 'QUARANTINED'::text) OR ((decided_at IS NOT NULL) AND (resolution IS NOT NULL)))),
    CONSTRAINT firewall_quarantine_state_check CHECK (((state)::text = ANY ((ARRAY['QUARANTINED'::character varying, 'RELEASED'::character varying, 'BLOCKED'::character varying])::text[])))
);


--
-- Name: firewall_repository_config; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.firewall_repository_config (
    repository_id uuid NOT NULL,
    mode character varying(20) DEFAULT 'AUDIT'::character varying NOT NULL,
    policy_id uuid,
    fail_mode character varying(20) DEFAULT 'FAIL_OPEN'::character varying NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT firewall_repository_config_fail_mode_check CHECK (((fail_mode)::text = ANY ((ARRAY['FAIL_OPEN'::character varying, 'FAIL_CLOSED'::character varying])::text[]))),
    CONSTRAINT firewall_repository_config_mode_check CHECK (((mode)::text = ANY ((ARRAY['OFF'::character varying, 'AUDIT'::character varying, 'QUARANTINE'::character varying])::text[])))
);


--
-- Name: firewall_violation; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.firewall_violation (
    id bigint NOT NULL,
    repository_id uuid,
    repository_name character varying(200) NOT NULL,
    purl character varying(1000) NOT NULL,
    policy_id uuid,
    rule_type character varying(40) NOT NULL,
    action character varying(10) NOT NULL,
    advisory_ids text[] DEFAULT '{}'::text[] NOT NULL,
    occurred_at timestamp with time zone DEFAULT now() NOT NULL,
    request_context jsonb DEFAULT '{}'::jsonb NOT NULL,
    CONSTRAINT firewall_violation_action_check CHECK (((action)::text = ANY ((ARRAY['WARN'::character varying, 'BLOCK'::character varying])::text[])))
);


--
-- Name: firewall_violation_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

CREATE SEQUENCE public.firewall_violation_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


--
-- Name: firewall_violation_id_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: -
--

ALTER SEQUENCE public.firewall_violation_id_seq OWNED BY public.firewall_violation.id;


--
-- Name: flyway_schema_history; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.flyway_schema_history (
    installed_rank integer NOT NULL,
    version character varying(50),
    description character varying(200) NOT NULL,
    type character varying(20) NOT NULL,
    script character varying(1000) NOT NULL,
    checksum integer,
    installed_by character varying(100) NOT NULL,
    installed_on timestamp without time zone DEFAULT now() NOT NULL,
    execution_time integer NOT NULL,
    success boolean NOT NULL
);


--
-- Name: group_members; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.group_members (
    group_repo_id uuid NOT NULL,
    member_repo_id uuid NOT NULL,
    sort_order integer DEFAULT 0 NOT NULL
);


--
-- Name: instance_secrets; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.instance_secrets (
    name character varying(100) NOT NULL,
    value text NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL
);


--
-- Name: known_logins; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.known_logins (
    user_id character varying(200) NOT NULL,
    address character varying(64) NOT NULL,
    last_login timestamp with time zone DEFAULT now() NOT NULL
);


--
-- Name: ldap_servers; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.ldap_servers (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    name character varying(200) NOT NULL,
    sort_order integer DEFAULT 0 NOT NULL,
    protocol character varying(10) DEFAULT 'ldap'::character varying NOT NULL,
    hostname character varying(500) NOT NULL,
    port integer DEFAULT 389 NOT NULL,
    search_base character varying(500) NOT NULL,
    auth_scheme character varying(50) DEFAULT 'simple'::character varying NOT NULL,
    auth_username character varying(500),
    auth_password character varying(500),
    connection_timeout integer DEFAULT 30 NOT NULL,
    retry_delay integer DEFAULT 300 NOT NULL,
    max_retries integer DEFAULT 3 NOT NULL,
    user_base_dn character varying(500),
    user_subtree boolean DEFAULT true NOT NULL,
    user_object_class character varying(100) DEFAULT 'inetOrgPerson'::character varying NOT NULL,
    user_id_attribute character varying(100) DEFAULT 'uid'::character varying NOT NULL,
    user_name_attribute character varying(100) DEFAULT 'cn'::character varying NOT NULL,
    user_email_attribute character varying(100) DEFAULT 'mail'::character varying NOT NULL,
    ldap_groups_as_roles boolean DEFAULT true NOT NULL,
    group_type character varying(50) DEFAULT 'dynamic'::character varying NOT NULL,
    group_base_dn character varying(500),
    group_subtree boolean DEFAULT true NOT NULL,
    group_object_class character varying(100) DEFAULT 'groupOfNames'::character varying,
    group_id_attribute character varying(100) DEFAULT 'cn'::character varying,
    group_member_attribute character varying(100) DEFAULT 'member'::character varying,
    group_member_format character varying(200) DEFAULT 'uid=${username},${dn}'::character varying,
    user_member_of_attribute character varying(100) DEFAULT 'memberOf'::character varying,
    enabled boolean DEFAULT true NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL
);


--
-- Name: negative_cache; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.negative_cache (
    repository_id uuid NOT NULL,
    path character varying(2048) NOT NULL,
    cached_at timestamp with time zone DEFAULT now() NOT NULL,
    expires_at timestamp with time zone NOT NULL
);


--
-- Name: network_settings; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.network_settings (
    id integer DEFAULT 1 NOT NULL,
    allowed_private_networks text DEFAULT ''::text NOT NULL,
    approved_http_proxies text DEFAULT ''::text NOT NULL,
    trusted_proxies text DEFAULT ''::text NOT NULL,
    upstreams_to_check text DEFAULT ''::text NOT NULL,
    take_upstreams_until timestamp with time zone,
    take_proxies_until timestamp with time zone,
    CONSTRAINT network_settings_id_check CHECK ((id = 1))
);


--
-- Name: npm_dist_tags; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.npm_dist_tags (
    repository_id uuid NOT NULL,
    package_name character varying(1001) NOT NULL,
    tag character varying(200) NOT NULL,
    component_id uuid NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL
);


--
-- Name: nvd_firewall_blocks; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.nvd_firewall_blocks (
    id bigint NOT NULL,
    "timestamp" timestamp with time zone DEFAULT now() NOT NULL,
    user_id character varying(200),
    repository character varying(200) NOT NULL,
    path character varying(2048) NOT NULL,
    component_key character varying(500) NOT NULL,
    max_cvss_score double precision NOT NULL,
    cve_details jsonb DEFAULT '[]'::jsonb NOT NULL
);


--
-- Name: nvd_firewall_blocks_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

CREATE SEQUENCE public.nvd_firewall_blocks_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


--
-- Name: nvd_firewall_blocks_id_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: -
--

ALTER SEQUENCE public.nvd_firewall_blocks_id_seq OWNED BY public.nvd_firewall_blocks.id;


--
-- Name: nvd_firewall_settings; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.nvd_firewall_settings (
    id integer DEFAULT 1 NOT NULL,
    enabled boolean DEFAULT false NOT NULL,
    api_key character varying(200),
    cvss_threshold double precision DEFAULT 7.0 NOT NULL,
    CONSTRAINT nvd_firewall_settings_id_check CHECK ((id = 1))
);


--
-- Name: nvd_firewall_whitelist; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.nvd_firewall_whitelist (
    id bigint NOT NULL,
    entry_type character varying(20) NOT NULL,
    value character varying(500) NOT NULL,
    reason character varying(500),
    added_at timestamp with time zone DEFAULT now() NOT NULL,
    added_by character varying(200),
    CONSTRAINT nvd_whitelist_type_check CHECK (((entry_type)::text = ANY ((ARRAY['COMPONENT'::character varying, 'CVE'::character varying])::text[])))
);


--
-- Name: nvd_firewall_whitelist_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

CREATE SEQUENCE public.nvd_firewall_whitelist_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


--
-- Name: nvd_firewall_whitelist_id_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: -
--

ALTER SEQUENCE public.nvd_firewall_whitelist_id_seq OWNED BY public.nvd_firewall_whitelist.id;


--
-- Name: nvd_sync_state; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.nvd_sync_state (
    id integer DEFAULT 1 NOT NULL,
    status character varying(20) DEFAULT 'IDLE'::character varying NOT NULL,
    mode character varying(20),
    started_at timestamp with time zone,
    last_sync_at timestamp with time zone,
    last_success_at timestamp with time zone,
    total_cves integer DEFAULT 0 NOT NULL,
    synced_cves integer DEFAULT 0 NOT NULL,
    total_results integer,
    error_message text,
    CONSTRAINT nvd_sync_state_id_check CHECK ((id = 1))
);


--
-- Name: outbound_proxy_settings; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.outbound_proxy_settings (
    id integer DEFAULT 1 NOT NULL,
    configured boolean DEFAULT false NOT NULL,
    enabled boolean DEFAULT false NOT NULL,
    host character varying(500),
    port integer DEFAULT 3128 NOT NULL,
    username character varying(500),
    password character varying(500),
    non_proxy_hosts character varying(2000),
    CONSTRAINT outbound_proxy_settings_id_check CHECK ((id = 1))
);


--
-- Name: privileges; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.privileges (
    name character varying(200) NOT NULL,
    type character varying(50) NOT NULL,
    description text,
    read_only boolean DEFAULT false NOT NULL,
    properties jsonb DEFAULT '{}'::jsonb NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL
);


--
-- Name: repositories; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.repositories (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    name character varying(200) NOT NULL,
    format character varying(50) NOT NULL,
    type character varying(20) NOT NULL,
    online boolean DEFAULT true NOT NULL,
    blob_store_name character varying(200) NOT NULL,
    attributes jsonb DEFAULT '{}'::jsonb NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL
);


--
-- Name: repository_cleanup_policies; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.repository_cleanup_policies (
    repository_id uuid NOT NULL,
    policy_name character varying(200) NOT NULL
);


--
-- Name: repository_permission_settings; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.repository_permission_settings (
    id integer DEFAULT 1 NOT NULL,
    enforced boolean NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_by character varying(200),
    CONSTRAINT repository_permission_settings_id_check CHECK ((id = 1))
);


--
-- Name: role_privileges; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.role_privileges (
    role_id character varying(200) NOT NULL,
    privilege_name character varying(200) NOT NULL
);


--
-- Name: role_roles; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.role_roles (
    parent_role_id character varying(200) NOT NULL,
    child_role_id character varying(200) NOT NULL
);


--
-- Name: roles; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.roles (
    id character varying(200) NOT NULL,
    name character varying(200) NOT NULL,
    description text,
    source character varying(100) DEFAULT 'default'::character varying NOT NULL,
    read_only boolean DEFAULT false NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL
);


--
-- Name: routing_rules; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.routing_rules (
    name character varying(200) NOT NULL,
    description text,
    mode character varying(20) DEFAULT 'BLOCK'::character varying NOT NULL,
    matchers jsonb DEFAULT '[]'::jsonb NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL
);


--
-- Name: scheduled_tasks; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.scheduled_tasks (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    name character varying(200) NOT NULL,
    type character varying(200) NOT NULL,
    cron_expression character varying(200),
    config jsonb DEFAULT '{}'::jsonb NOT NULL,
    enabled boolean DEFAULT true NOT NULL,
    current_state character varying(50) DEFAULT 'WAITING'::character varying NOT NULL,
    last_run timestamp with time zone,
    last_run_result character varying(50),
    next_run timestamp with time zone,
    message text,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    run_id uuid,
    lease_until timestamp with time zone
);


--
-- Name: ssl_certificates; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.ssl_certificates (
    id uuid DEFAULT gen_random_uuid() NOT NULL,
    pem text NOT NULL,
    subject_cn character varying(500),
    issuer_cn character varying(500),
    issuer_org character varying(500),
    fingerprint character varying(100) NOT NULL,
    issued_on timestamp with time zone,
    expires_on timestamp with time zone,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    trusted boolean DEFAULT true NOT NULL
);


--
-- Name: user_roles; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.user_roles (
    user_id character varying(200) NOT NULL,
    role_id character varying(200) NOT NULL
);


--
-- Name: users; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.users (
    user_id character varying(200) NOT NULL,
    first_name character varying(200) NOT NULL,
    last_name character varying(200) NOT NULL,
    email character varying(500) NOT NULL,
    password_hash character varying(500) NOT NULL,
    status character varying(50) DEFAULT 'ACTIVE'::character varying NOT NULL,
    source character varying(100) DEFAULT 'default'::character varying NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    token_stamp character varying(36)
);


--
-- Name: audit_log id; Type: DEFAULT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.audit_log ALTER COLUMN id SET DEFAULT nextval('public.audit_log_id_seq'::regclass);


--
-- Name: cve_affected_products id; Type: DEFAULT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.cve_affected_products ALTER COLUMN id SET DEFAULT nextval('public.cve_affected_products_id_seq'::regclass);


--
-- Name: firewall_violation id; Type: DEFAULT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.firewall_violation ALTER COLUMN id SET DEFAULT nextval('public.firewall_violation_id_seq'::regclass);


--
-- Name: nvd_firewall_blocks id; Type: DEFAULT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.nvd_firewall_blocks ALTER COLUMN id SET DEFAULT nextval('public.nvd_firewall_blocks_id_seq'::regclass);


--
-- Name: nvd_firewall_whitelist id; Type: DEFAULT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.nvd_firewall_whitelist ALTER COLUMN id SET DEFAULT nextval('public.nvd_firewall_whitelist_id_seq'::regclass);


--
-- Data for Name: advisory; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: advisory_affected; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: advisory_sync_state; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: anonymous_access_settings; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.anonymous_access_settings VALUES
	(1, false, 'anonymous', 'NexusAuthorizingRealm');


--
-- Data for Name: assets; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.assets VALUES
	('b39a255d-a374-42d9-a3e5-e6a6f20c1fb4', '1cb978f6-f6f7-45bd-9ac2-f0edaf5db158', '39a6fbe2-3634-4372-93cf-0d0736425849', 'nuget', 'v3-flatcontainer/upgrade.library/1.0.0/upgrade.library.nuspec', 'nuget-hosted@vol-608/chap-770/40d87a80-80ae-4884-b8f0-4508206b9bf7', 'application/xml', 245, '219bf8c11e30a5fd502e91cf78417d7c', 'b2f88df20b0dc40a5439fcc2f027690b3272218a', '282f09924e085752f5e50f932c3999bad88cd212b01f42c27dd6a8e0b061a2ca', 'c2203b2593299a725a1a5ae9009e4e6c7756d897a2d21e5e058bc7dec4e5c91b950ded97578771e4af8bd7f4b6221c6ecd486a43a5db54e18bfa0254033ce5d7', false, NULL, '2026-12-27 18:46:30.369238+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 18:46:30.369238+00', '2026-12-27 18:46:30.369238+00'),
	('685c6bbb-0542-4d71-8db0-6f8017435d93', '36d445e4-2152-4baf-aa0c-8bec6ca2a8ae', '098a4f3e-5fee-4984-918b-04c7b06218ec', 'maven2', 'com/example/upgrade/library/1.0.0/library-1.0.0.pom', 'maven-releases@vol-490/chap-644/e7af308e-a102-41b0-a793-ec2bc9b966a8', 'application/xml', 189, '72255956eda78fe9aecafac55f6db8ab', '8ef02caffdffba9327f45d2c486e1de0b4f97a4c', '518d3cdd9315154a5afd78343ffcda000d74d175bff7dc4a348f1bc99bd85f96', '8a0f2086aa8e364db2057e5c67e9c7a0b35d39fe40e372ad28b63ba6d98c13bf05034bf89789027168a4a9bdb583ea327d430b190e682813380166074cd08d54', false, '2026-12-27 18:46:31.208757+00', '2026-12-27 18:46:30.224251+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 18:46:30.224251+00', '2026-12-27 18:46:30.224251+00'),
	('99d59179-b851-46ca-9b6b-f080476f9780', '91042bd7-d766-45ec-b5db-1e80f7bf6987', '4db198ff-6bd6-46e2-a32d-5dff1ab91d32', 'maven2', 'com/example/upgrade/library/1.1.0-SNAPSHOT/library-1.1.0-20260101.120000-1.jar', 'maven-snapshots@vol-352/chap-405/507f129c-4c68-4576-8ccd-c06855e85ff3', 'application/octet-stream', 275, 'c29398874c3417c02086ecabf1b51e36', 'b8f08b534232f68213d4a3b14fc3f6497763aab1', 'ac3f6aee59b1869baf025e77302302aaa803c8db27ca34e8f685933618bcff3d', '71a13f50ad2bb0eb2fa4747a8ce8cac3e5e379437c3ba38630403eac2b2567902172da349a468aa5e4bd1284dc2b4d976f15af18e308585b39a5117ccab93e8d', false, '2026-12-27 18:46:31.210986+00', '2026-12-27 18:46:30.235924+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 18:46:30.235924+00', '2026-12-27 18:46:30.235924+00'),
	('6209d176-c377-402c-bb45-3ccd3216cd77', '91042bd7-d766-45ec-b5db-1e80f7bf6987', '4db198ff-6bd6-46e2-a32d-5dff1ab91d32', 'maven2', 'com/example/upgrade/library/1.1.0-SNAPSHOT/library-1.1.0-20260101.120000-1.pom', 'maven-snapshots@vol-352/chap-405/13207c0e-8ed2-463a-8126-cfe2a31e1bc0', 'application/xml', 198, '2dbbe998b4d8f86b97e185513495a6ed', '6d9ebc9945db26667eb55f38a542931d8b9dffe6', 'cbe2cb98fdcb4bfb2b8429db85688dcaf3c27db64f3d31722027595386889655', 'cc13cb4d01a2e2e9535f73c17f4906dc3fa255e25806f31ba309721685ab7f7285c38a36736b57c285a5d9d37a06cd99237c8644a8a463e034cd2df44de9081f', false, '2026-12-27 18:46:31.212706+00', '2026-12-27 18:46:30.242919+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 18:46:30.242919+00', '2026-12-27 18:46:30.242919+00'),
	('e046e435-0506-45d9-a8d8-40c4d31b226a', 'fe17eb79-74ac-463d-a9eb-922feeab4b05', '12fbf0cc-a102-430d-87d4-d2957deaa998', 'maven2', 'com/example/upgrade/library/2.0.0/library-2.0.0.jar', 'team@vol-363/chap-463/15029073-3c38-4319-9b03-00451ddd7bdd', 'application/octet-stream', 266, 'acc37315fc8e18362ef116bafa60ec4e', '5ae8e2ebd4a46e753c55603da6957b143e3732bf', '0207e10831351a4832dd8e3ca832227453d868ba43481ddab2fd083d3583fc53', '180000ec6f6d035b40c821547ad52e9f2d516bc9329181c39b5dcb929bd6a6214c1e114ae7871170cf9f83b0e97c615d7b5e0b7641c69174949680de27c9a09c', false, '2026-12-27 18:46:31.214448+00', '2026-12-27 18:46:30.254951+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 18:46:30.254951+00', '2026-12-27 18:46:30.254951+00'),
	('d840723b-7180-45b7-a6cf-ae983085a7f6', 'fe17eb79-74ac-463d-a9eb-922feeab4b05', '12fbf0cc-a102-430d-87d4-d2957deaa998', 'maven2', 'com/example/upgrade/library/2.0.0/library-2.0.0.pom', 'team@vol-363/chap-463/0e882f5f-b47b-4f1c-917d-eef736045edf', 'application/xml', 189, '7fc583362bdd7d83e2f4ff097c3a8305', 'dc7a950a26d2b7daf49d6ae0ec375a35f0c5500f', '0318f77664761d84144bd9445518e8ed414dda22ff655a48b55f768718b3a5a0', '4d767eb461e61684593f6e1c5c6bbe64b666ff251138bb5d8365c9400f8f83c9238e7b5c70298b97e389c495920f2d341f7e97f90b3efef93c177950a6707df9', false, '2026-12-27 18:46:31.216077+00', '2026-12-27 18:46:30.261932+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 18:46:30.261932+00', '2026-12-27 18:46:30.261932+00'),
	('b6d24500-c6ff-41e7-a654-8f4408313eb2', '1ad39311-6516-48b4-93c3-95d11cf7ae58', '480e719f-cf21-4c9b-9ce3-3601dc5ec750', 'npm', '-/upgrade-library-1.0.0.tgz', 'npm-hosted@vol-962/chap-995/99fee0fe-3201-4b10-a9d6-36a2f5f9f8e1', 'application/gzip', 206, '4eb87705fab6dbc7645a29a4dbd15f44', '0adf8cd04e537fa9edb8941fc62da9ae3a707961', 'eae71149802cf777374d50f697d34a19b224740a6c0bfecc33847861da09d467', '465ff24c910c2dbe96a308565fd613050d027a03d184318444ddbcdc48779d73e9110bcb9f3a2e0014d49ba67cc99b43cc6edc6239c012a21a25d8346b89cffb', false, '2026-12-27 18:46:31.220315+00', '2026-12-27 18:46:30.282035+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 18:46:30.282035+00', '2026-12-27 18:46:30.282035+00'),
	('520aa68c-e0de-4c10-b5d9-47f7e83c45fd', '1ad39311-6516-48b4-93c3-95d11cf7ae58', '3576fab2-c68e-4af2-a303-ed6f9f191ee5', 'npm', '-/upgrade-library-1.1.0.tgz', 'npm-hosted@vol-962/chap-995/f6ff0fbe-9a12-4c4d-a74b-409b5f8c823a', 'application/gzip', 206, '27f2e1c8a3ac3017cfa08d5137dad210', 'cfcd26e0ef0f79ba86e514047c1fa74e4fc39577', '7e7bfa069f4c52f08dd329e8af13c55ff68aa839d36d637d607089b72048df90', 'c97edc17c3c749363af9e5c75db5876b89608eb46778b8c10adb162654788d47b5a8310e10c72929bce066e275702941ab94ac6d02de2c5bea589ead0eac544f', false, '2026-12-27 18:46:31.221847+00', '2026-12-27 18:46:30.302058+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 18:46:30.302058+00', '2026-12-27 18:46:30.302058+00'),
	('f54cbae9-7039-4d05-97fb-5087d6f01be8', '1ad39311-6516-48b4-93c3-95d11cf7ae58', '101149a4-9323-412e-87c3-b9c1c20accf6', 'npm', '@upgrade/scoped/-/scoped-1.0.0.tgz', 'npm-hosted@vol-962/chap-995/61b5b1b5-77bb-46e4-bea1-c0845de0ec35', 'application/gzip', 206, '3704e5b76517734214f65b29139d769b', '00b54e9270adcc3b9b8b6744fe952e7e7350f0e1', 'd6f013d10a1f2b1e44b508549d8111d64ec00781188d59aad245bf06a49985c5', '6a2b9af7e0f6cb52845d22cff895b591e3d5ce6780a206ec7cf01e02c1e07860abc400f1835b07d87fbf5a825213ab73ba018b5092bc39538476d6f9053949b6', false, '2026-12-27 18:46:31.223333+00', '2026-12-27 18:46:30.316573+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 18:46:30.316573+00', '2026-12-27 18:46:30.316573+00'),
	('0cdb4f8e-b24f-4256-bbb7-3d1812167e07', '5af205d6-569d-4a42-859c-1d49f22e9279', '9116e82d-fff1-4c62-a857-feb442be3b22', 'pypi', 'packages/upgrade_library-1.0.0-py3-none-any.whl', 'pypi-hosted@vol-909/chap-613/032a26e9-d1fa-421c-b569-7624564f2929', 'application/octet-stream', 367, 'bbca5a4e3b571e4f5591003cbe4af6a5', 'bf2675ddd6fb282a519d433cf2aca506f68f2304', 'c94d409dd1798f1f56418239152657d8a51036651c0830eae0c044e90eaa1f2f', '3d5526860cd2742afac5fd0cc49a301d9d8a098be4da979b93ea121e3d6969ba99c5a1161da232e867816c6a8a7c9dbde9f3588fa856b43d9b9a483bb55a64e4', false, '2026-12-27 18:46:31.225339+00', '2026-12-27 18:46:30.341999+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 18:46:30.341999+00', '2026-12-27 18:46:30.341999+00'),
	('69dc4a12-d29a-4929-b669-302f76bd1466', '1cb978f6-f6f7-45bd-9ac2-f0edaf5db158', '39a6fbe2-3634-4372-93cf-0d0736425849', 'nuget', 'v3-flatcontainer/upgrade.library/1.0.0/upgrade.library.1.0.0.nupkg', 'nuget-hosted@vol-608/chap-770/f72b5816-688b-4d42-9f7e-324fd4a62dd8', 'application/zip', 507, 'e980e1b83e2815b14b62e86a9755e6f4', '9c38fc95add2f835c7d5d5f2b16dda072ae6ca45', '7bdb1f2754d03884c6340287b3430040ed1a0c7ef4242456bf13dfd7765445d1', '546d1e30d6340947c5a869c133c10d07151e100cb3426142295f02c31f2a7a1eed74fccd4dbddb06d1085e272cfc48dad3165649312e8cddf104e38758483102', false, '2026-12-27 18:46:31.227352+00', '2026-12-27 18:46:30.369238+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 18:46:30.369238+00', '2026-12-27 18:46:30.369238+00'),
	('b558abcd-4aba-43e5-a72b-97fa136cd74f', 'c3f424d0-987f-456f-9dba-e9eef50e8d86', 'c639b4b4-7e42-49bc-ba2c-7441248b9255', 'raw', 'docs/every-byte.bin', 'team@vol-363/chap-463/d1f660dc-55b3-43dc-827d-b9440fc60e9f', 'application/octet-stream', 256, 'e2c865db4162bed963bfaa9ef6ac18f0', '4916d6bdb7f78e6803698cab32d1586ea457dfc8', '40aff2e9d2d8922e47afd4648e6967497158785fbd1da870e7110266bf944880', '1e7b80bc8edc552c8feeb2780e111477e5bc70465fac1a77b29b35980c3f0ce4a036a6c9462036824bd56801e62af7e9feba5c22ed8a5af877bf7de117dcac6d', false, '2026-12-27 18:46:31.228891+00', '2026-12-27 18:46:30.3783+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 18:46:30.3783+00', '2026-12-27 18:46:30.3783+00'),
	('4dd14b2e-66c8-4a60-a139-e837bc6cf191', 'b74e3d13-928e-4911-a62d-4ec5c65d704e', '1d4ff683-4bc0-480d-a641-6ace5c9e4bc1', 'raw', 'hello.txt', 'raw-hosted@vol-919/chap-412/271c8a2c-f883-435f-90b9-c13323cc5da0', 'text/plain', 30, '1f2fde9fa86c855915c5d5635bb4f1d7', 'e53a400df6b92b2813aed3f47560803cb253b12e', '958c0c961c4931801379eb9f4b0b6a2ea8ca0a1a9949d1ab210854d732910e55', '532981ccc142be732502929ad55aedc117471105c7775f1566b2fb0493574c9924cd4831699dfa3de1dc22ffb61bc8b2f9b81fd40931a27ebad30143e5d91bd2', false, '2026-12-27 18:46:31.231016+00', '2026-12-27 18:46:30.394148+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 18:46:30.394148+00', '2026-12-27 18:46:30.394148+00'),
	('e2c1be25-f9ad-47cb-9601-1e9de30f9637', 'c42c6ff3-906a-48bf-9aef-78e3f99e8c56', NULL, 'docker', 'v2/team/app/blobs/sha256:519bbf4427ce65cd05f107f39ad9b781e44ef756339f8343303f898f41e110d0', 'docker-hosted@vol-959/chap-861/d43d1dee-520c-4a0f-9f74-9b70814d8986', 'application/octet-stream', 86, NULL, NULL, '519bbf4427ce65cd05f107f39ad9b781e44ef756339f8343303f898f41e110d0', NULL, false, NULL, '2026-12-27 18:46:30.413396+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 18:46:30.413396+00', '2026-12-27 18:46:30.431661+00'),
	('aa214a62-c53a-4ecd-a8af-8e93fb1662eb', 'c42c6ff3-906a-48bf-9aef-78e3f99e8c56', NULL, 'docker', 'v2/team/app/blobs/sha256:0f0c35c31c327ace87753e09dc6f5f4875b912e15e079f1e051583dc3c03e3e8', 'docker-hosted@vol-959/chap-861/c88e90ea-2a45-499d-89bd-90e92e6dc002', 'application/octet-stream', 108, NULL, NULL, '0f0c35c31c327ace87753e09dc6f5f4875b912e15e079f1e051583dc3c03e3e8', NULL, false, NULL, '2026-12-27 18:46:30.423259+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 18:46:30.423259+00', '2026-12-27 18:46:30.431661+00'),
	('f1654040-acb3-480b-8fab-f13b69b42cbc', '36d445e4-2152-4baf-aa0c-8bec6ca2a8ae', '098a4f3e-5fee-4984-918b-04c7b06218ec', 'maven2', 'com/example/upgrade/library/1.0.0/library-1.0.0.jar', 'maven-releases@vol-490/chap-644/71a86bff-9923-4d61-81f2-26c2803b2001', 'application/octet-stream', 266, '530541ffe033805c3e735cbc1970d1e9', 'd203f39514bdb332e382e4b508ed59a2387cddb7', 'b7b6060b3b801e0130da7d4b19aa79ffc07f34156f34e81b2b97d68c26a9e19d', '7697c8d9eb7f8f929e17d3e393d527683ada7c83ced367c88b8efc10f41551898a60f8c5cf101f49c0b43752bc60471d9ece7d9b156b417340d25d16b93c1cd7', false, '2026-12-27 18:46:31.206921+00', '2026-12-27 18:46:30.212017+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 18:46:30.212017+00', '2026-12-27 18:46:30.212017+00'),
	('d65cfb45-6486-4110-aa66-163af963b1c7', 'c42c6ff3-906a-48bf-9aef-78e3f99e8c56', NULL, 'docker', 'v2/team/app/manifests/1.0', 'docker-hosted@vol-959/chap-861/63531dce-9445-4ffa-8753-c5646b3d5e9c', 'application/vnd.docker.distribution.manifest.v2+json', 439, NULL, NULL, 'ffcc36f52a919eec52b1e837d1545ea14f42b5070dae99ae92f6e7f951d80ab7', NULL, false, '2026-12-27 18:46:31.237732+00', '2026-12-27 18:46:30.431661+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 18:46:30.431661+00', '2026-12-27 18:46:30.431661+00'),
	('15825e11-9792-43fc-8c36-ee4ace7e2cb8', 'c42c6ff3-906a-48bf-9aef-78e3f99e8c56', NULL, 'docker', 'v2/team/app/manifests/sha256:ffcc36f52a919eec52b1e837d1545ea14f42b5070dae99ae92f6e7f951d80ab7', 'docker-hosted@vol-959/chap-861/63531dce-9445-4ffa-8753-c5646b3d5e9c', 'application/vnd.docker.distribution.manifest.v2+json', 439, NULL, NULL, 'ffcc36f52a919eec52b1e837d1545ea14f42b5070dae99ae92f6e7f951d80ab7', NULL, false, '2026-12-27 18:46:31.237732+00', '2026-12-27 18:46:30.431661+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 18:46:30.431661+00', '2026-12-27 18:46:30.431661+00'),
	('335eae83-85da-46df-8e58-0607343bb98e', '35b15e6c-8394-4f2f-af79-587f8dd7aa7a', 'fca9a678-d632-414b-a0b3-ddac9596d8a2', 'maven2', 'aopalliance/aopalliance/1.0/aopalliance-1.0.jar', 'team@vol-363/chap-463/6d88e138-906a-4303-93e7-8ac901f437c6', 'application/java-archive', 4467, '04177054e180d09e3998808efa0401c7', '0235ba8b489512805ac13a8f9ea77a1ca5ebe3e8', '0addec670fedcd3f113c5c8091d783280d23f75e3acb841b61a9cdb079376a08', '3f44a932d8c00cfeee2eb057bcd7c301a2d029063e0a916e1e20b3aec4877d19d67a2fd8aaf58fa2d5a00133d1602128a7f50912ffb6cabc7b0fdc7fbda3f8a1', false, '2026-12-27 18:46:31.241141+00', '2026-12-27 18:46:30.718564+00', 'proxy', NULL, '{}', '2026-12-27 18:46:30.718564+00', '2026-12-27 18:46:30.718564+00'),
	('7787c306-495e-4536-8abf-0699055ed0e2', '069456eb-4e8e-439e-8746-751b52f1a5fe', '27406317-d70d-4bff-9177-2dd7d69e07f4', 'maven2', 'aopalliance/aopalliance/1.0/aopalliance-1.0.pom', 'team@vol-363/chap-463/7e3fc7b4-2152-4c9e-8575-52b462213c7a', 'text/xml', 363, '9888dc04fe79d5afcf43e2697691fff9', '5128a2b0efbba460a1178d07773618e0986ea152', '26e82330157d6b844b67a8064945e206581e772977183e3e31fec6058aa9a59b', 'e15970e4dfe9a5df2d105a5f220f9950b0932e3e3d50534098e21ba2a602da375ecc17e5c0e54af8cf120da50c9148e749ed87e5153353b53bf92f8fced47425', false, '2026-12-27 18:46:31.24275+00', '2026-12-27 18:46:30.841918+00', 'proxy', NULL, '{}', '2026-12-27 18:46:30.841918+00', '2026-12-27 18:46:30.841918+00'),
	('5d9685da-6a41-43b5-b6ab-2bb4c6e422e0', 'b2c376b0-c618-4af8-baa4-ab79ffc688e6', '4337e145-6bf1-4f80-9009-99fae68f004c', 'maven2', 'aopalliance/aopalliance/1.0/aopalliance-1.0.jar', 'maven-central@vol-237/chap-289/020ee8b4-327c-4169-84a7-746fa2dd8ac6', 'application/java-archive', 4467, '04177054e180d09e3998808efa0401c7', '0235ba8b489512805ac13a8f9ea77a1ca5ebe3e8', '0addec670fedcd3f113c5c8091d783280d23f75e3acb841b61a9cdb079376a08', '3f44a932d8c00cfeee2eb057bcd7c301a2d029063e0a916e1e20b3aec4877d19d67a2fd8aaf58fa2d5a00133d1602128a7f50912ffb6cabc7b0fdc7fbda3f8a1', false, '2026-12-27 18:46:31.239446+00', '2026-12-27 18:46:30.650918+00', 'proxy', NULL, '{}', '2026-12-27 18:46:30.650918+00', '2026-12-27 18:46:30.650918+00');


--
-- Data for Name: audit_log; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.audit_log VALUES
	(1, '2026-12-27 18:46:30.21629+00', 'deployer', 'UPLOAD', 'maven-releases', 'com/example/upgrade/library/1.0.0/library-1.0.0.jar', NULL, 266, '127.0.0.1', 'maven2', NULL),
	(2, '2026-12-27 18:46:30.225134+00', 'deployer', 'UPLOAD', 'maven-releases', 'com/example/upgrade/library/1.0.0/library-1.0.0.pom', NULL, 189, '127.0.0.1', 'maven2', NULL),
	(3, '2026-12-27 18:46:30.236864+00', 'deployer', 'UPLOAD', 'maven-snapshots', 'com/example/upgrade/library/1.1.0-SNAPSHOT/library-1.1.0-20260101.120000-1.jar', NULL, 275, '127.0.0.1', 'maven2', NULL),
	(4, '2026-12-27 18:46:30.243616+00', 'deployer', 'UPLOAD', 'maven-snapshots', 'com/example/upgrade/library/1.1.0-SNAPSHOT/library-1.1.0-20260101.120000-1.pom', NULL, 198, '127.0.0.1', 'maven2', NULL),
	(5, '2026-12-27 18:46:30.256063+00', 'deployer', 'UPLOAD', 'team-releases', 'com/example/upgrade/library/2.0.0/library-2.0.0.jar', NULL, 266, '127.0.0.1', 'maven2', NULL),
	(6, '2026-12-27 18:46:30.262662+00', 'deployer', 'UPLOAD', 'team-releases', 'com/example/upgrade/library/2.0.0/library-2.0.0.pom', NULL, 189, '127.0.0.1', 'maven2', NULL),
	(7, '2026-12-27 18:46:30.284738+00', 'deployer', 'UPLOAD', 'npm-hosted', 'upgrade-library', NULL, 742, '127.0.0.1', 'npm', NULL),
	(8, '2026-12-27 18:46:30.293263+00', 'deployer', 'DOWNLOAD', 'npm-hosted', 'upgrade-library', NULL, 623, '127.0.0.1', 'npm', 7),
	(9, '2026-12-27 18:46:30.303361+00', 'deployer', 'UPLOAD', 'npm-hosted', 'upgrade-library', NULL, 742, '127.0.0.1', 'npm', NULL),
	(10, '2026-12-27 18:46:30.308192+00', 'deployer', 'DOWNLOAD', 'npm-hosted', 'upgrade-library', NULL, 1018, '127.0.0.1', 'npm', 4),
	(11, '2026-12-27 18:46:30.317949+00', 'deployer', 'UPLOAD', 'npm-hosted', '@upgrade/scoped', NULL, 726, '127.0.0.1', 'npm', NULL),
	(12, '2026-12-27 18:46:30.322377+00', 'deployer', 'DOWNLOAD', 'npm-hosted', '@upgrade/scoped', NULL, 630, '127.0.0.1', 'npm', 3),
	(13, '2026-12-27 18:46:30.342909+00', 'deployer', 'UPLOAD', 'pypi-hosted', '', NULL, 910, '127.0.0.1', 'pypi', NULL),
	(14, '2026-12-27 18:46:30.371421+00', 'deployer', 'UPLOAD', 'nuget-hosted', 'api/v2/package', NULL, 677, '127.0.0.1', 'nuget', NULL),
	(15, '2026-12-27 18:46:30.378948+00', 'deployer', 'UPLOAD', 'team-files', 'docs/every-byte.bin', NULL, 256, '127.0.0.1', 'raw', NULL),
	(16, '2026-12-27 18:46:30.394912+00', 'deployer', 'UPLOAD', 'raw-hosted', 'hello.txt', NULL, 30, '127.0.0.1', 'raw', NULL),
	(17, '2026-12-27 18:46:30.414582+00', 'deployer', 'UPLOAD', 'docker-hosted', 'v2/team/app/blobs/uploads/ed393e4c-63b3-47e3-9f32-086367dfc899', NULL, 86, '127.0.0.1', 'docker', NULL),
	(18, '2026-12-27 18:46:30.423847+00', 'deployer', 'UPLOAD', 'docker-hosted', 'v2/team/app/blobs/uploads/c02ba716-beae-4f43-af98-1017536ced4b', NULL, 108, '127.0.0.1', 'docker', NULL),
	(19, '2026-12-27 18:46:30.434146+00', 'deployer', 'UPLOAD', 'docker-hosted', 'v2/team/app/manifests/1.0', NULL, 439, '127.0.0.1', 'docker', NULL),
	(20, '2026-12-27 18:46:30.652298+00', 'deployer', 'PROXY_FETCH', 'maven-central', 'aopalliance/aopalliance/1.0/aopalliance-1.0.jar', 'https://repo1.maven.org/maven2/aopalliance/aopalliance/1.0/aopalliance-1.0.jar', 4467, '127.0.0.1', 'maven2', 16),
	(21, '2026-12-27 18:46:30.654436+00', 'deployer', 'DOWNLOAD', 'maven-central', 'aopalliance/aopalliance/1.0/aopalliance-1.0.jar', NULL, 4467, '127.0.0.1', 'maven2', 219),
	(22, '2026-12-27 18:46:30.719886+00', 'deployer', 'PROXY_FETCH', 'partner', 'aopalliance/aopalliance/1.0/aopalliance-1.0.jar', 'https://repo1.maven.org/maven2/aopalliance/aopalliance/1.0/aopalliance-1.0.jar', 4467, '127.0.0.1', 'maven2', 6),
	(23, '2026-12-27 18:46:30.721459+00', 'deployer', 'DOWNLOAD', 'partner', 'aopalliance/aopalliance/1.0/aopalliance-1.0.jar', NULL, 4467, '127.0.0.1', 'maven2', 65),
	(24, '2026-12-27 18:46:30.842961+00', 'admin', 'PROXY_FETCH', 'guarded', 'aopalliance/aopalliance/1.0/aopalliance-1.0.pom', 'https://repo1.maven.org/maven2/aopalliance/aopalliance/1.0/aopalliance-1.0.pom', 363, '127.0.0.1', 'maven2', 7),
	(25, '2026-12-27 18:46:31.207151+00', 'admin', 'DOWNLOAD', 'maven-releases', 'com/example/upgrade/library/1.0.0/library-1.0.0.jar', NULL, 266, '127.0.0.1', 'maven2', 2),
	(26, '2026-12-27 18:46:31.209178+00', 'admin', 'DOWNLOAD', 'maven-releases', 'com/example/upgrade/library/1.0.0/library-1.0.0.pom', NULL, 189, '127.0.0.1', 'maven2', 1),
	(27, '2026-12-27 18:46:31.211359+00', 'admin', 'DOWNLOAD', 'maven-snapshots', 'com/example/upgrade/library/1.1.0-SNAPSHOT/library-1.1.0-20260101.120000-1.jar', NULL, 275, '127.0.0.1', 'maven2', 2),
	(28, '2026-12-27 18:46:31.213204+00', 'admin', 'DOWNLOAD', 'maven-snapshots', 'com/example/upgrade/library/1.1.0-SNAPSHOT/library-1.1.0-20260101.120000-1.pom', NULL, 198, '127.0.0.1', 'maven2', 1),
	(29, '2026-12-27 18:46:31.214813+00', 'admin', 'DOWNLOAD', 'team-releases', 'com/example/upgrade/library/2.0.0/library-2.0.0.jar', NULL, 266, '127.0.0.1', 'maven2', 1),
	(30, '2026-12-27 18:46:31.216422+00', 'admin', 'DOWNLOAD', 'team-releases', 'com/example/upgrade/library/2.0.0/library-2.0.0.pom', NULL, 189, '127.0.0.1', 'maven2', 1),
	(31, '2026-12-27 18:46:31.219067+00', 'admin', 'DOWNLOAD', 'team-maven', 'com/example/upgrade/library/2.0.0/library-2.0.0.jar', NULL, 266, '127.0.0.1', 'maven2', 2),
	(32, '2026-12-27 18:46:31.220666+00', 'admin', 'DOWNLOAD', 'npm-hosted', '-/upgrade-library-1.0.0.tgz', NULL, 206, '127.0.0.1', 'npm', 1),
	(33, '2026-12-27 18:46:31.222228+00', 'admin', 'DOWNLOAD', 'npm-hosted', '-/upgrade-library-1.1.0.tgz', NULL, 206, '127.0.0.1', 'npm', 1),
	(34, '2026-12-27 18:46:31.223626+00', 'admin', 'DOWNLOAD', 'npm-hosted', '@upgrade/scoped/-/scoped-1.0.0.tgz', NULL, 206, '127.0.0.1', 'npm', 1),
	(35, '2026-12-27 18:46:31.225691+00', 'admin', 'DOWNLOAD', 'pypi-hosted', 'packages/upgrade_library-1.0.0-py3-none-any.whl', NULL, 367, '127.0.0.1', 'pypi', 1),
	(36, '2026-12-27 18:46:31.22769+00', 'admin', 'DOWNLOAD', 'nuget-hosted', 'v3-flatcontainer/upgrade.library/1.0.0/upgrade.library.1.0.0.nupkg', NULL, 507, '127.0.0.1', 'nuget', 1),
	(37, '2026-12-27 18:46:31.229402+00', 'admin', 'DOWNLOAD', 'team-files', 'docs/every-byte.bin', NULL, 256, '127.0.0.1', 'raw', 1),
	(38, '2026-12-27 18:46:31.231371+00', 'admin', 'DOWNLOAD', 'raw-hosted', 'hello.txt', NULL, 30, '127.0.0.1', 'raw', 1),
	(39, '2026-12-27 18:46:31.234569+00', 'admin', 'DOWNLOAD', 'docker-hosted', 'v2/team/app/blobs/sha256:519bbf4427ce65cd05f107f39ad9b781e44ef756339f8343303f898f41e110d0', NULL, 86, '127.0.0.1', 'docker', 2),
	(40, '2026-12-27 18:46:31.236124+00', 'admin', 'DOWNLOAD', 'docker-hosted', 'v2/team/app/blobs/sha256:0f0c35c31c327ace87753e09dc6f5f4875b912e15e079f1e051583dc3c03e3e8', NULL, 108, '127.0.0.1', 'docker', 1),
	(41, '2026-12-27 18:46:31.238097+00', 'admin', 'DOWNLOAD', 'docker-hosted', 'v2/team/app/manifests/1.0', NULL, 439, '127.0.0.1', 'docker', 2),
	(42, '2026-12-27 18:46:31.239822+00', 'admin', 'DOWNLOAD', 'maven-central', 'aopalliance/aopalliance/1.0/aopalliance-1.0.jar', NULL, 4467, '127.0.0.1', 'maven2', 1),
	(43, '2026-12-27 18:46:31.241519+00', 'admin', 'DOWNLOAD', 'partner', 'aopalliance/aopalliance/1.0/aopalliance-1.0.jar', NULL, 4467, '127.0.0.1', 'maven2', 1);


--
-- Data for Name: blob_deletions; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: blob_store_checks; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: blob_stores; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.blob_stores VALUES
	('default', 'file', '{"path": "data/blobs/default"}', 'STARTED', '2026-12-27 18:46:26.663984+00', '2026-12-27 18:46:26.663984+00'),
	('maven-releases', 'File', '{"path": "data/blobs/maven-releases"}', 'STARTED', '2026-12-27 18:46:28.633701+00', '2026-12-27 18:46:28.633701+00'),
	('maven-snapshots', 'File', '{"path": "data/blobs/maven-snapshots"}', 'STARTED', '2026-12-27 18:46:28.645214+00', '2026-12-27 18:46:28.645214+00'),
	('maven-central', 'File', '{"path": "data/blobs/maven-central"}', 'STARTED', '2026-12-27 18:46:28.647191+00', '2026-12-27 18:46:28.647191+00'),
	('maven-public', 'File', '{"path": "data/blobs/maven-public"}', 'STARTED', '2026-12-27 18:46:28.648914+00', '2026-12-27 18:46:28.648914+00'),
	('npm-hosted', 'File', '{"path": "data/blobs/npm-hosted"}', 'STARTED', '2026-12-27 18:46:28.6642+00', '2026-12-27 18:46:28.6642+00'),
	('npm-proxy', 'File', '{"path": "data/blobs/npm-proxy"}', 'STARTED', '2026-12-27 18:46:28.666164+00', '2026-12-27 18:46:28.666164+00'),
	('npm-public', 'File', '{"path": "data/blobs/npm-public"}', 'STARTED', '2026-12-27 18:46:28.668018+00', '2026-12-27 18:46:28.668018+00'),
	('pypi-hosted', 'File', '{"path": "data/blobs/pypi-hosted"}', 'STARTED', '2026-12-27 18:46:28.672389+00', '2026-12-27 18:46:28.672389+00'),
	('pypi-proxy', 'File', '{"path": "data/blobs/pypi-proxy"}', 'STARTED', '2026-12-27 18:46:28.673898+00', '2026-12-27 18:46:28.673898+00'),
	('pypi-public', 'File', '{"path": "data/blobs/pypi-public"}', 'STARTED', '2026-12-27 18:46:28.67545+00', '2026-12-27 18:46:28.67545+00'),
	('nuget-hosted', 'File', '{"path": "data/blobs/nuget-hosted"}', 'STARTED', '2026-12-27 18:46:28.679246+00', '2026-12-27 18:46:28.679246+00'),
	('nuget-proxy', 'File', '{"path": "data/blobs/nuget-proxy"}', 'STARTED', '2026-12-27 18:46:28.681107+00', '2026-12-27 18:46:28.681107+00'),
	('nuget-public', 'File', '{"path": "data/blobs/nuget-public"}', 'STARTED', '2026-12-27 18:46:28.682758+00', '2026-12-27 18:46:28.682758+00'),
	('raw-hosted', 'File', '{"path": "data/blobs/raw-hosted"}', 'STARTED', '2026-12-27 18:46:28.686127+00', '2026-12-27 18:46:28.686127+00'),
	('docker-hosted', 'File', '{"path": "data/blobs/docker-hosted"}', 'STARTED', '2026-12-27 18:46:28.688188+00', '2026-12-27 18:46:28.688188+00'),
	('docker-hub-proxy', 'File', '{"path": "data/blobs/docker-hub-proxy"}', 'STARTED', '2026-12-27 18:46:28.689786+00', '2026-12-27 18:46:28.689786+00'),
	('docker-public', 'File', '{"path": "data/blobs/docker-public"}', 'STARTED', '2026-12-27 18:46:28.691325+00', '2026-12-27 18:46:28.691325+00'),
	('team', 'File', '{"path": "data/blobs/team"}', 'STARTED', '2026-12-27 18:46:30.006488+00', '2026-12-27 18:46:30.006488+00');


--
-- Data for Name: cleanup_policies; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.cleanup_policies VALUES
	('old-snapshots', 'maven2', 'Upgrade test', '{"lastDownloadedDays": 30}', '2026-12-27 18:46:30.880934+00'),
	('unused-files', 'raw', 'Upgrade test', '{"lastDownloaded": 365}', '2026-12-27 18:46:30.916999+00');


--
-- Data for Name: components; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.components VALUES
	('098a4f3e-5fee-4984-918b-04c7b06218ec', '36d445e4-2152-4baf-aa0c-8bec6ca2a8ae', 'maven2', 'com.example.upgrade', 'library', '1.0.0', '{}', '2026-12-27 18:46:30.212017+00', '2026-12-27 18:46:30.212017+00'),
	('4db198ff-6bd6-46e2-a32d-5dff1ab91d32', '91042bd7-d766-45ec-b5db-1e80f7bf6987', 'maven2', 'com.example.upgrade', 'library', '1.1.0-SNAPSHOT', '{}', '2026-12-27 18:46:30.235924+00', '2026-12-27 18:46:30.235924+00'),
	('12fbf0cc-a102-430d-87d4-d2957deaa998', 'fe17eb79-74ac-463d-a9eb-922feeab4b05', 'maven2', 'com.example.upgrade', 'library', '2.0.0', '{}', '2026-12-27 18:46:30.254951+00', '2026-12-27 18:46:30.254951+00'),
	('480e719f-cf21-4c9b-9ce3-3601dc5ec750', '1ad39311-6516-48b4-93c3-95d11cf7ae58', 'npm', NULL, 'upgrade-library', '1.0.0', '{"manifest": {"main": "index.js", "name": "upgrade-library", "version": "1.0.0"}}', '2026-12-27 18:46:30.282035+00', '2026-12-27 18:46:30.282035+00'),
	('3576fab2-c68e-4af2-a303-ed6f9f191ee5', '1ad39311-6516-48b4-93c3-95d11cf7ae58', 'npm', NULL, 'upgrade-library', '1.1.0', '{"manifest": {"main": "index.js", "name": "upgrade-library", "version": "1.1.0"}}', '2026-12-27 18:46:30.302058+00', '2026-12-27 18:46:30.302058+00'),
	('101149a4-9323-412e-87c3-b9c1c20accf6', '1ad39311-6516-48b4-93c3-95d11cf7ae58', 'npm', '@upgrade', 'scoped', '1.0.0', '{"manifest": {"main": "index.js", "name": "@upgrade/scoped", "version": "1.0.0"}}', '2026-12-27 18:46:30.316573+00', '2026-12-27 18:46:30.316573+00'),
	('9116e82d-fff1-4c62-a857-feb442be3b22', '5af205d6-569d-4a42-859c-1d49f22e9279', 'pypi', NULL, 'upgrade-library', '1.0.0', '{}', '2026-12-27 18:46:30.341999+00', '2026-12-27 18:46:30.341999+00'),
	('39a6fbe2-3634-4372-93cf-0d0736425849', '1cb978f6-f6f7-45bd-9ac2-f0edaf5db158', 'nuget', NULL, 'upgrade.library', '1.0.0', '{"authors": "upgrade-test", "originalId": "Upgrade.Library", "description": "Upgrade test", "dependencies": "[]", "originalVersion": "1.0.0"}', '2026-12-27 18:46:30.369238+00', '2026-12-27 18:46:30.369238+00'),
	('c639b4b4-7e42-49bc-ba2c-7441248b9255', 'c3f424d0-987f-456f-9dba-e9eef50e8d86', 'raw', 'docs', 'every-byte.bin', '1', '{}', '2026-12-27 18:46:30.3783+00', '2026-12-27 18:46:30.3783+00'),
	('1d4ff683-4bc0-480d-a641-6ace5c9e4bc1', 'b74e3d13-928e-4911-a62d-4ec5c65d704e', 'raw', NULL, 'hello.txt', '1', '{}', '2026-12-27 18:46:30.394148+00', '2026-12-27 18:46:30.394148+00'),
	('ea3ce652-f232-4408-8de6-2801382d8acb', 'c42c6ff3-906a-48bf-9aef-78e3f99e8c56', 'docker', 'team', 'app', '1.0', '{}', '2026-12-27 18:46:30.431661+00', '2026-12-27 18:46:30.431661+00'),
	('4337e145-6bf1-4f80-9009-99fae68f004c', 'b2c376b0-c618-4af8-baa4-ab79ffc688e6', 'maven2', 'aopalliance', 'aopalliance', '1.0', '{}', '2026-12-27 18:46:30.650918+00', '2026-12-27 18:46:30.650918+00'),
	('fca9a678-d632-414b-a0b3-ddac9596d8a2', '35b15e6c-8394-4f2f-af79-587f8dd7aa7a', 'maven2', 'aopalliance', 'aopalliance', '1.0', '{}', '2026-12-27 18:46:30.718564+00', '2026-12-27 18:46:30.718564+00'),
	('27406317-d70d-4bff-9177-2dd7d69e07f4', '069456eb-4e8e-439e-8746-751b52f1a5fe', 'maven2', 'aopalliance', 'aopalliance', '1.0', '{}', '2026-12-27 18:46:30.841918+00', '2026-12-27 18:46:30.841918+00');


--
-- Data for Name: cve_affected_products; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: cve_entries; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: directory_roles; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: firewall_component_facts; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.firewall_component_facts VALUES
	('pkg:maven/aopalliance/aopalliance@1.0', 'maven', 'UNKNOWN', NULL, '{}', NULL, NULL, NULL, 0, NULL, '2026-12-27 18:46:30.851793+00', '2026-12-27 18:46:30.851793+00');


--
-- Data for Name: firewall_enforcement_settings; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.firewall_enforcement_settings VALUES
	(1, true, true, '2026-12-27 18:46:30.774993+00', '2026-12-27 18:46:30.774993+00', 'admin');


--
-- Data for Name: firewall_exemption; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: firewall_policy; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.firewall_policy VALUES
	('11f4c922-d183-41a9-9a51-93570f8c4e5d', 'Default', 'Blocks components with a critical advisory (CVSS >= 9.0) and components flagged as malicious. Applies to repositories in QUARANTINE mode while firewall enforcement is switched on.', true, '2026-12-27 18:46:26.719062+00', 'system'),
	('4a06cb91-bf6d-434e-81f6-0733562a1363', 'Nothing unknown', 'Upgrade test', false, '2026-12-27 18:46:30.741928+00', 'admin');


--
-- Data for Name: firewall_policy_rule; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.firewall_policy_rule VALUES
	('62f5a0f7-40bc-4d3a-9808-6720b625c4c7', '11f4c922-d183-41a9-9a51-93570f8c4e5d', 'CVSS_THRESHOLD', 'BLOCK', '{"minScore": 9.0}', true),
	('40fee102-55d7-407e-a1fb-4409f935ff56', '11f4c922-d183-41a9-9a51-93570f8c4e5d', 'KNOWN_MALICIOUS', 'BLOCK', '{}', true),
	('ceda8f47-ca1b-415a-a46d-b690cefef6c7', '4a06cb91-bf6d-434e-81f6-0733562a1363', 'UNKNOWN_COMPONENT', 'BLOCK', '{}', true),
	('5c22889c-78f6-406b-a316-a7200eaa8042', '4a06cb91-bf6d-434e-81f6-0733562a1363', 'CVSS_THRESHOLD', 'WARN', '{"minScore": 7.5}', false);


--
-- Data for Name: firewall_quarantine; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.firewall_quarantine VALUES
	('8a931883-6d3a-4da3-9077-d638e7518e52', '069456eb-4e8e-439e-8746-751b52f1a5fe', 'guarded', 'pkg:maven/aopalliance/aopalliance@1.0', NULL, 'aopalliance/aopalliance/1.0/aopalliance-1.0.pom', NULL, 'QUARANTINED', 'UNKNOWN_COMPONENT', NULL, '4a06cb91-bf6d-434e-81f6-0733562a1363', '{"path": "aopalliance/aopalliance/1.0/aopalliance-1.0.pom", "rules": [{"action": "BLOCK", "reason": "no advisory source has any entry for pkg:maven/aopalliance/aopalliance@1.0", "ruleType": "UNKNOWN_COMPONENT"}], "outcome": "CLEAN", "request": {"user": "admin", "method": "GET", "clientIp": "127.0.0.1"}, "policyName": "Nothing unknown", "componentKey": "pkg:maven/aopalliance/aopalliance@1.0", "decisionReason": "QUARANTINED"}', '2026-12-27 18:46:30.857794+00', '2026-12-27 18:46:31.244746+00', 2, NULL, '2026-12-27 18:46:30.857794+00', NULL, NULL, NULL, NULL, '2026-12-27 18:46:30.857794+00', '2026-12-27 18:46:30.857794+00');


--
-- Data for Name: firewall_repository_config; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.firewall_repository_config VALUES
	('069456eb-4e8e-439e-8746-751b52f1a5fe', 'QUARANTINE', '4a06cb91-bf6d-434e-81f6-0733562a1363', 'FAIL_CLOSED', '2026-12-27 18:46:30.762485+00', '2026-12-27 18:46:30.770805+00');


--
-- Data for Name: firewall_violation; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.firewall_violation VALUES
	(1, '069456eb-4e8e-439e-8746-751b52f1a5fe', 'guarded', 'pkg:maven/aopalliance/aopalliance@1.0', '4a06cb91-bf6d-434e-81f6-0733562a1363', 'UNKNOWN_COMPONENT', 'BLOCK', '{}', '2026-12-27 18:46:30.861508+00', '{"ip": "127.0.0.1", "mode": "QUARANTINE", "path": "aopalliance/aopalliance/1.0/aopalliance-1.0.pom", "rule": "UNKNOWN_COMPONENT", "user": "admin", "phase": "enforcement", "method": "GET", "policy": "Nothing unknown", "blocked": true, "sources": [], "decision": "QUARANTINED", "enforced": true, "exempted": false, "failMode": "FAIL_CLOSED", "findings": [], "undecided": false, "confidence": null, "modeSource": "repository-config", "ruleAction": "BLOCK", "ruleReason": "no advisory source has any entry for pkg:maven/aopalliance/aopalliance@1.0", "preExisting": false, "quarantined": true, "findingCount": 0, "quarantineId": "8a931883-6d3a-4da3-9077-d638e7518e52", "failModeApplied": false, "assignedPolicyId": "4a06cb91-bf6d-434e-81f6-0733562a1363", "nextEvaluationAt": "2026-12-27T18:46:30.857794Z", "quarantineReason": "UNKNOWN_COMPONENT", "enforcementDeferred": false}');


--
-- Data for Name: flyway_schema_history; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.flyway_schema_history VALUES
	(1, '1', 'initial schema', 'SQL', 'V1__initial_schema.sql', -408607876, 'megarepo', '2026-12-27 19:46:26.633048', 19, true),
	(2, '2', 'seed default data', 'SQL', 'V2__seed_default_data.sql', 1848789643, 'megarepo', '2026-12-27 19:46:26.661966', 2, true),
	(3, '3', 'fix admin password', 'SQL', 'V3__fix_admin_password.sql', 205642938, 'megarepo', '2026-12-27 19:46:26.667461', 0, true),
	(4, '4', 'audit log', 'SQL', 'V4__audit_log.sql', 2060672486, 'megarepo', '2026-12-27 19:46:26.67002', 2, true),
	(5, '5', 'ldap servers', 'SQL', 'V5__ldap_servers.sql', -1898986587, 'megarepo', '2026-12-27 19:46:26.673995', 2, true),
	(6, '6', 'ssl certificates', 'SQL', 'V6__ssl_certificates.sql', 1908406901, 'megarepo', '2026-12-27 19:46:26.678252', 1, true),
	(7, '7', 'add nx viewer role', 'SQL', 'V7__add_nx_viewer_role.sql', -292269773, 'megarepo', '2026-12-27 19:46:26.680973', 0, true),
	(8, '8', 'nvd firewall', 'SQL', 'V8__nvd_firewall.sql', 1546130384, 'megarepo', '2026-12-27 19:46:26.682976', 6, true),
	(9, '9', 'fix maven format string', 'SQL', 'V9__fix_maven_format_string.sql', 1148310618, 'megarepo', '2026-12-27 19:46:26.6914', 1, true),
	(10, '10', 'outbound proxy settings', 'SQL', 'V10__outbound_proxy_settings.sql', 1126607902, 'megarepo', '2026-12-27 19:46:26.694513', 1, true),
	(11, '11', 'firewall policies', 'SQL', 'V11__firewall_policies.sql', -180926744, 'megarepo', '2026-12-27 19:46:26.697557', 3, true),
	(12, '12', 'firewall advisories', 'SQL', 'V12__firewall_advisories.sql', -801022850, 'megarepo', '2026-12-27 19:46:26.703805', 3, true),
	(13, '13', 'firewall violations', 'SQL', 'V13__firewall_violations.sql', 906803202, 'megarepo', '2026-12-27 19:46:26.708963', 2, true),
	(14, '14', 'advisory affected name index', 'SQL', 'V14__advisory_affected_name_index.sql', 1891181663, 'megarepo', '2026-12-27 19:46:26.713497', 1, true),
	(15, '15', 'advisory sync task', 'SQL', 'V15__advisory_sync_task.sql', 1468125406, 'megarepo', '2026-12-27 19:46:26.716066', 0, true),
	(16, '16', 'firewall enforcement', 'SQL', 'V16__firewall_enforcement.sql', 2113978701, 'megarepo', '2026-12-27 19:46:26.717992', 2, true),
	(17, '17', 'firewall quarantine exemptions', 'SQL', 'V17__firewall_quarantine_exemptions.sql', -447660537, 'megarepo', '2026-12-27 19:46:26.72264', 6, true),
	(18, '18', 'firewall migrate nvd whitelist', 'SQL', 'V18__firewall_migrate_nvd_whitelist.sql', -478895288, 'megarepo', '2026-12-27 19:46:26.732163', 1, true),
	(19, '19', 'firewall phase2 tasks', 'SQL', 'V19__firewall_phase2_tasks.sql', -1291781987, 'megarepo', '2026-12-27 19:46:26.734659', 0, true),
	(20, '20', 'instance secrets', 'SQL', 'V20__instance_secrets.sql', 101653990, 'megarepo', '2026-12-27 19:46:26.73671', 1, true),
	(21, '21', 'retire published passwords', 'SQL', 'V21__retire_published_passwords.sql', -1944279160, 'megarepo', '2026-12-27 19:46:26.739177', 0, true),
	(22, '22', 'unique component coordinates', 'SQL', 'V22__unique_component_coordinates.sql', 1454173432, 'megarepo', '2026-12-27 19:46:26.741244', 3, true),
	(23, '23', 'npm dist tags and write policy', 'SQL', 'V23__npm_dist_tags_and_write_policy.sql', 1036215158, 'megarepo', '2026-12-27 19:46:26.746888', 1, true),
	(24, '24', 'background tasks audit retention user status', 'SQL', 'V24__background_tasks_audit_retention_user_status.sql', 373367228, 'megarepo', '2026-12-27 19:46:26.750049', 1, true),
	(25, '25', 'repository permissions', 'SQL', 'V25__repository_permissions.sql', -1210369622, 'megarepo', '2026-12-27 19:46:26.753029', 1, true),
	(26, '26', 'company network', 'SQL', 'V26__company_network.sql', 718409969, 'megarepo', '2026-12-27 19:46:26.756191', 3, true),
	(27, '27', 'deferred blob deletion', 'SQL', 'V27__deferred_blob_deletion.sql', -1662768568, 'megarepo', '2026-12-27 19:46:26.761234', 2, true);


--
-- Data for Name: group_members; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.group_members VALUES
	('c312e3cd-a0a3-4947-95ca-0d2e33f76127', '36d445e4-2152-4baf-aa0c-8bec6ca2a8ae', 0),
	('c312e3cd-a0a3-4947-95ca-0d2e33f76127', '91042bd7-d766-45ec-b5db-1e80f7bf6987', 1),
	('c312e3cd-a0a3-4947-95ca-0d2e33f76127', 'b2c376b0-c618-4af8-baa4-ab79ffc688e6', 2),
	('94548817-b611-487a-8bc9-9e7334e9476b', '1ad39311-6516-48b4-93c3-95d11cf7ae58', 0),
	('94548817-b611-487a-8bc9-9e7334e9476b', '3b923db7-0007-4a00-b30f-0703ff9e1c0d', 1),
	('af64dd29-cd84-4ae0-add5-243b5a5bbf07', '5af205d6-569d-4a42-859c-1d49f22e9279', 0),
	('af64dd29-cd84-4ae0-add5-243b5a5bbf07', '8edc30a7-692f-4868-8c67-f5ddeb386300', 1),
	('ea538dee-617a-4f2f-94a4-dc0f48a9887c', '1cb978f6-f6f7-45bd-9ac2-f0edaf5db158', 0),
	('ea538dee-617a-4f2f-94a4-dc0f48a9887c', '2e68e7b9-bb8c-4791-8ada-cb1ef6e6c3a8', 1),
	('e53b5dbc-cdd2-4b65-b980-e2c3a2479537', 'c42c6ff3-906a-48bf-9aef-78e3f99e8c56', 0),
	('e53b5dbc-cdd2-4b65-b980-e2c3a2479537', '9b68821c-bce3-409c-9b56-76780a66c8c1', 1),
	('ed5159b3-dc09-4318-b0d4-0a235cd7a889', 'fe17eb79-74ac-463d-a9eb-922feeab4b05', 0),
	('ed5159b3-dc09-4318-b0d4-0a235cd7a889', 'b2c376b0-c618-4af8-baa4-ab79ffc688e6', 1);


--
-- Data for Name: instance_secrets; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.instance_secrets VALUES
	('jwt-signing-secret', 'rAbuog6xlpIiugCTD03ZQXCXFcEPj60NU1obh79324skBBo0m-YcNb6OUbwfMNPE', '2026-12-27 18:46:27.660956+00'),
	('initial-admin-password-hash', '$2a$10$DomqCL1Sk.sME3GldrKwH.3BPqyHPrq0Mb6x4BxDg50OfIk3Gu.ge', '2026-12-27 18:46:28.494796+00');


--
-- Data for Name: known_logins; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.known_logins VALUES
	('admin', '127.0.0.1', '2026-12-27 18:46:29.621564+00'),
	('deployer', '127.0.0.1', '2026-12-27 18:46:30.192019+00');


--
-- Data for Name: ldap_servers; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.ldap_servers VALUES
	('35944748-f7f8-4bc2-9633-21cbc85373fe', 'directory', 1, 'ldaps', 'ldap.example.com', 636, 'dc=example,dc=com', 'SIMPLE', 'cn=upgrade-test', 'upgrade-test-ldap', 5, 0, 0, 'ou=people', true, 'inetOrgPerson', 'uid', 'cn', 'mail', false, 'STATIC', NULL, false, NULL, NULL, NULL, NULL, NULL, false, '2026-12-27 18:46:30.90121+00', '2026-12-27 18:46:30.90121+00');


--
-- Data for Name: negative_cache; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: network_settings; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.network_settings VALUES
	(1, '10.20.0.0/16', '', '10.20.30.40', '', NULL, NULL);


--
-- Data for Name: npm_dist_tags; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.npm_dist_tags VALUES
	('1ad39311-6516-48b4-93c3-95d11cf7ae58', 'upgrade-library', 'latest', '3576fab2-c68e-4af2-a303-ed6f9f191ee5', '2026-12-27 18:46:30.302058+00'),
	('1ad39311-6516-48b4-93c3-95d11cf7ae58', '@upgrade/scoped', 'latest', '101149a4-9323-412e-87c3-b9c1c20accf6', '2026-12-27 18:46:30.316573+00');


--
-- Data for Name: nvd_firewall_blocks; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: nvd_firewall_settings; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.nvd_firewall_settings VALUES
	(1, false, NULL, 7);


--
-- Data for Name: nvd_firewall_whitelist; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: nvd_sync_state; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.nvd_sync_state VALUES
	(1, 'IDLE', NULL, NULL, NULL, NULL, 0, 0, NULL, NULL);


--
-- Data for Name: outbound_proxy_settings; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.outbound_proxy_settings VALUES
	(1, true, false, 'proxy.example.com', 3129, 'upgrade-test', 'upgrade-test-proxy', 'localhost,*.example.com');


--
-- Data for Name: privileges; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.privileges VALUES
	('nx-all', 'wildcard', 'All permissions', true, '{"pattern": "nexus:*"}', '2026-12-27 18:46:26.663984+00'),
	('nx-repository-view-*-*-*', 'repository-view', 'All repository view permissions', true, '{"format": "*", "actions": "*", "repository": "*"}', '2026-12-27 18:46:26.663984+00'),
	('nx-repository-admin-*-*-*', 'repository-admin', 'All repository admin permissions', true, '{"format": "*", "actions": "*", "repository": "*"}', '2026-12-27 18:46:26.663984+00'),
	('nx-blobstores-all', 'application', 'All blob store permissions', true, '{"domain": "blobstores", "actions": "*"}', '2026-12-27 18:46:26.663984+00'),
	('nx-users-all', 'application', 'All user permissions', true, '{"domain": "users", "actions": "*"}', '2026-12-27 18:46:26.663984+00'),
	('nx-roles-all', 'application', 'All role permissions', true, '{"domain": "roles", "actions": "*"}', '2026-12-27 18:46:26.663984+00'),
	('nx-repository-view-*-*-browse', 'repository-view', 'Browse all repositories', true, '{"format": "*", "actions": "browse", "repository": "*"}', '2026-12-27 18:46:26.663984+00'),
	('nx-repository-view-*-*-read', 'repository-view', 'Read all repositories', true, '{"format": "*", "actions": "read", "repository": "*"}', '2026-12-27 18:46:26.663984+00');


--
-- Data for Name: repositories; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.repositories VALUES
	('36d445e4-2152-4baf-aa0c-8bec6ca2a8ae', 'maven-releases', 'maven2', 'HOSTED', true, 'maven-releases', '{"storage": {"writePolicy": "ALLOW_ONCE"}}', '2026-12-27 18:46:28.64279+00', '2026-12-27 18:46:28.64279+00'),
	('91042bd7-d766-45ec-b5db-1e80f7bf6987', 'maven-snapshots', 'maven2', 'HOSTED', true, 'maven-snapshots', '{"storage": {"writePolicy": "ALLOW"}}', '2026-12-27 18:46:28.646205+00', '2026-12-27 18:46:28.646205+00'),
	('b2c376b0-c618-4af8-baa4-ab79ffc688e6', 'maven-central', 'maven2', 'PROXY', true, 'maven-central', '{"proxy": {"remoteUrl": "https://repo1.maven.org/maven2/"}}', '2026-12-27 18:46:28.648053+00', '2026-12-27 18:46:28.648053+00'),
	('c312e3cd-a0a3-4947-95ca-0d2e33f76127', 'maven-public', 'maven2', 'GROUP', true, 'maven-public', '{"group": {"memberNames": ["maven-releases", "maven-snapshots", "maven-central"]}}', '2026-12-27 18:46:28.64974+00', '2026-12-27 18:46:28.64974+00'),
	('1ad39311-6516-48b4-93c3-95d11cf7ae58', 'npm-hosted', 'npm', 'HOSTED', true, 'npm-hosted', '{"storage": {"writePolicy": "ALLOW_ONCE"}}', '2026-12-27 18:46:28.665175+00', '2026-12-27 18:46:28.665175+00'),
	('3b923db7-0007-4a00-b30f-0703ff9e1c0d', 'npm-proxy', 'npm', 'PROXY', true, 'npm-proxy', '{"proxy": {"remoteUrl": "https://registry.npmjs.org/"}}', '2026-12-27 18:46:28.667111+00', '2026-12-27 18:46:28.667111+00'),
	('94548817-b611-487a-8bc9-9e7334e9476b', 'npm-public', 'npm', 'GROUP', true, 'npm-public', '{"group": {"memberNames": ["npm-hosted", "npm-proxy"]}}', '2026-12-27 18:46:28.668917+00', '2026-12-27 18:46:28.668917+00'),
	('5af205d6-569d-4a42-859c-1d49f22e9279', 'pypi-hosted', 'pypi', 'HOSTED', true, 'pypi-hosted', '{"storage": {"writePolicy": "ALLOW_ONCE"}}', '2026-12-27 18:46:28.673137+00', '2026-12-27 18:46:28.673137+00'),
	('8edc30a7-692f-4868-8c67-f5ddeb386300', 'pypi-proxy', 'pypi', 'PROXY', true, 'pypi-proxy', '{"proxy": {"remoteUrl": "https://pypi.org/simple/"}}', '2026-12-27 18:46:28.67464+00', '2026-12-27 18:46:28.67464+00'),
	('af64dd29-cd84-4ae0-add5-243b5a5bbf07', 'pypi-public', 'pypi', 'GROUP', true, 'pypi-public', '{"group": {"memberNames": ["pypi-hosted", "pypi-proxy"]}}', '2026-12-27 18:46:28.676152+00', '2026-12-27 18:46:28.676152+00'),
	('1cb978f6-f6f7-45bd-9ac2-f0edaf5db158', 'nuget-hosted', 'nuget', 'HOSTED', true, 'nuget-hosted', '{"storage": {"writePolicy": "ALLOW_ONCE"}}', '2026-12-27 18:46:28.680242+00', '2026-12-27 18:46:28.680242+00'),
	('2e68e7b9-bb8c-4791-8ada-cb1ef6e6c3a8', 'nuget-proxy', 'nuget', 'PROXY', true, 'nuget-proxy', '{"proxy": {"remoteUrl": "https://api.nuget.org/v3/index.json"}}', '2026-12-27 18:46:28.681929+00', '2026-12-27 18:46:28.681929+00'),
	('ea538dee-617a-4f2f-94a4-dc0f48a9887c', 'nuget-public', 'nuget', 'GROUP', true, 'nuget-public', '{"group": {"memberNames": ["nuget-hosted", "nuget-proxy"]}}', '2026-12-27 18:46:28.68346+00', '2026-12-27 18:46:28.68346+00'),
	('b74e3d13-928e-4911-a62d-4ec5c65d704e', 'raw-hosted', 'raw', 'HOSTED', true, 'raw-hosted', '{"storage": {"writePolicy": "ALLOW"}}', '2026-12-27 18:46:28.687037+00', '2026-12-27 18:46:28.687037+00'),
	('c42c6ff3-906a-48bf-9aef-78e3f99e8c56', 'docker-hosted', 'docker', 'HOSTED', true, 'docker-hosted', '{"storage": {"writePolicy": "ALLOW"}}', '2026-12-27 18:46:28.688977+00', '2026-12-27 18:46:28.688977+00'),
	('9b68821c-bce3-409c-9b56-76780a66c8c1', 'docker-hub-proxy', 'docker', 'PROXY', true, 'docker-hub-proxy', '{"proxy": {"remoteUrl": "https://registry-1.docker.io/"}}', '2026-12-27 18:46:28.690585+00', '2026-12-27 18:46:28.690585+00'),
	('e53b5dbc-cdd2-4b65-b980-e2c3a2479537', 'docker-public', 'docker', 'GROUP', true, 'docker-public', '{"group": {"memberNames": ["docker-hosted", "docker-hub-proxy"]}}', '2026-12-27 18:46:28.69205+00', '2026-12-27 18:46:28.69205+00'),
	('c3f424d0-987f-456f-9dba-e9eef50e8d86', 'team-files', 'raw', 'HOSTED', true, 'team', '{"storage": {"writePolicy": "ALLOW"}}', '2026-12-27 18:46:30.021825+00', '2026-12-27 18:46:30.021825+00'),
	('fe17eb79-74ac-463d-a9eb-922feeab4b05', 'team-releases', 'maven2', 'HOSTED', true, 'team', '{"storage": {"writePolicy": "ALLOW_ONCE"}}', '2026-12-27 18:46:30.03025+00', '2026-12-27 18:46:30.03025+00'),
	('069456eb-4e8e-439e-8746-751b52f1a5fe', 'guarded', 'maven2', 'PROXY', true, 'team', '{"proxy": {"remoteUrl": "https://repo1.maven.org/maven2/"}}', '2026-12-27 18:46:30.12635+00', '2026-12-27 18:46:30.12635+00'),
	('ed5159b3-dc09-4318-b0d4-0a235cd7a889', 'team-maven', 'maven2', 'GROUP', true, 'team', '{"group": {"memberNames": ["team-releases", "maven-central"]}}', '2026-12-27 18:46:30.131372+00', '2026-12-27 18:46:30.131372+00'),
	('35b15e6c-8394-4f2f-af79-587f8dd7aa7a', 'partner', 'maven2', 'PROXY', true, 'team', '{"proxy": {"password": "upgrade-test-upstream", "username": "upgrade-test", "remoteUrl": "https://repo1.maven.org/maven2/", "routingRule": "no-internal"}}', '2026-12-27 18:46:30.120627+00', '2026-12-27 18:46:30.930965+00');


--
-- Data for Name: repository_cleanup_policies; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.repository_cleanup_policies VALUES
	('c3f424d0-987f-456f-9dba-e9eef50e8d86', 'unused-files');


--
-- Data for Name: repository_permission_settings; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.repository_permission_settings VALUES
	(1, true, '2026-12-27 18:46:30.921739+00', 'admin');


--
-- Data for Name: role_privileges; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.role_privileges VALUES
	('nx-admin', 'nx-all'),
	('nx-anonymous', 'nx-repository-view-*-*-browse'),
	('nx-anonymous', 'nx-repository-view-*-*-read'),
	('nx-viewer', 'nx-repository-view-*-*-browse'),
	('nx-viewer', 'nx-repository-view-*-*-read'),
	('nx-publisher', 'nx-repository-view-*-*-browse'),
	('nx-publisher', 'nx-repository-view-*-*-read'),
	('nx-publisher', 'nx-repository-view-*-*-add'),
	('nx-publisher', 'nx-repository-view-*-*-edit'),
	('nx-repository-manager', 'nx-repository-admin-*-*-*'),
	('nx-repository-manager', 'nx-repository-view-*-*-browse'),
	('nx-repository-manager', 'nx-repository-view-*-*-read'),
	('team-deployer', 'nx-repository-view-*-*-edit'),
	('team-deployer', 'nx-repository-view-*-*-read'),
	('team-deployer', 'nx-repository-view-*-*-add'),
	('team-deployer', 'nx-repository-view-*-*-browse');


--
-- Data for Name: role_roles; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.role_roles VALUES
	('team-deployer', 'nx-anonymous');


--
-- Data for Name: roles; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.roles VALUES
	('nx-admin', 'nx-admin', 'Administrator Role', 'default', true, '2026-12-27 18:46:26.663984+00', '2026-12-27 18:46:26.663984+00'),
	('nx-anonymous', 'nx-anonymous', 'Anonymous Role', 'default', true, '2026-12-27 18:46:26.663984+00', '2026-12-27 18:46:26.663984+00'),
	('nx-viewer', 'nx-viewer', 'Read-only viewer role (default for LDAP users)', 'default', true, '2026-12-27 18:46:26.681608+00', '2026-12-27 18:46:26.681608+00'),
	('nx-publisher', 'nx-publisher', 'Read, publish and replace artifacts in all repositories, for example for CI', 'default', true, '2026-12-27 18:46:26.75382+00', '2026-12-27 18:46:26.75382+00'),
	('nx-repository-manager', 'nx-repository-manager', 'Create, change and delete repositories, and read them', 'default', true, '2026-12-27 18:46:26.75382+00', '2026-12-27 18:46:26.75382+00'),
	('team-deployer', 'Team deployer', 'May publish', 'default', false, '2026-12-27 18:46:29.859314+00', '2026-12-27 18:46:29.859314+00');


--
-- Data for Name: routing_rules; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.routing_rules VALUES
	('no-internal', 'Upgrade test', 'BLOCK', '{"patterns": ["^/com/example/.*"]}', '2026-12-27 18:46:30.888693+00');


--
-- Data for Name: scheduled_tasks; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.scheduled_tasks VALUES
	('a4347fa5-0929-4b0a-8ca5-ee990f60fe72', 'Advisory sync (repository firewall)', 'security.advisory.sync', '0 30 2 * * ?', '{}', true, 'WAITING', NULL, NULL, '2026-12-27 19:46:26.716893+00', NULL, '2026-12-27 18:46:26.716893+00', NULL, NULL),
	('79109df0-c6e1-41ec-945a-d6bb4355f6a1', 'Firewall quarantine re-evaluation', 'security.firewall.quarantine.reevaluate', '0 */15 * * * ?', '{}', true, 'WAITING', NULL, NULL, '2026-12-27 19:01:26.735456+00', NULL, '2026-12-27 18:46:26.735456+00', NULL, NULL),
	('4c4a1729-e2dc-413e-a75e-109db4e2f99b', 'Firewall exemption expiry', 'security.firewall.exemption.expiry', '0 0 6 * * ?', '{}', true, 'WAITING', NULL, NULL, '2026-12-27 20:46:26.735456+00', NULL, '2026-12-27 18:46:26.735456+00', NULL, NULL),
	('662623bf-2875-4382-852a-909b2e9f6504', 'Firewall component facts resolution', 'security.firewall.facts.resolve', '0 3/10 * * * ?', '{}', true, 'WAITING', NULL, NULL, '2026-12-27 19:06:26.735456+00', NULL, '2026-12-27 18:46:26.735456+00', NULL, NULL),
	('16cca299-83d6-4ea1-b5c5-08bd57a73dba', 'Purge old audit log entries', 'audit.purge', '0 0 4 * * ?', '{}', true, 'WAITING', NULL, NULL, '2026-12-28 18:46:26.750819+00', NULL, '2026-12-27 18:46:26.750819+00', NULL, NULL),
	('59e4ad91-3488-40c9-ae40-90050e29bbd8', 'Check blob stores', 'blobstore.check', '0 0 5 ? * SUN', '{}', true, 'WAITING', NULL, NULL, '2026-12-27 19:46:26.76211+00', NULL, '2026-12-27 18:46:26.76211+00', NULL, NULL),
	('ac5c5f18-9e3e-4849-bb38-66eeaacd687a', 'Cleanup repositories', 'repository.cleanup', '0 0 1 * * ?', '{}', true, 'WAITING', NULL, NULL, '2026-12-28 01:00:00+00', NULL, '2026-12-27 18:46:26.663984+00', NULL, NULL),
	('5cec64ee-0263-4576-8fa8-c66183dab4f8', 'Compact blob store', 'blobstore.compact', '0 0 2 * * ?', '{"blobStoreName": "default"}', true, 'WAITING', NULL, NULL, '2026-12-28 02:00:00+00', NULL, '2026-12-27 18:46:26.663984+00', NULL, NULL),
	('f247a6d6-3e98-4219-8e19-2b57cf5b1609', 'Purge negative cache', 'proxy.negative-cache.purge', '0 */15 * * * ?', '{}', true, 'WAITING', NULL, NULL, '2026-12-27 19:00:00+00', NULL, '2026-12-27 18:46:26.663984+00', NULL, NULL),
	('871ec53c-7098-4ab7-bed1-aa216cbfaa29', 'NVD firewall sync', 'security.nvd.sync', '0 0 3 * * ?', '{}', true, 'WAITING', NULL, NULL, '2026-12-28 03:00:00+00', NULL, '2026-12-27 18:46:26.68426+00', NULL, NULL);


--
-- Data for Name: ssl_certificates; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: user_roles; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.user_roles VALUES
	('admin', 'nx-admin'),
	('anonymous', 'nx-anonymous'),
	('deployer', 'team-deployer'),
	('former-colleague', 'team-deployer');


--
-- Data for Name: users; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.users VALUES
	('anonymous', 'Anonymous', 'User', 'anonymous@example.com', '!no-password', 'ACTIVE', 'default', '2026-12-27 18:46:26.663984+00', '2026-12-27 18:46:26.739899+00', NULL),
	('admin', 'Administrator', '', 'admin@example.com', '$2a$10$tR4jsK5Xd2HSyoQTllL.fOW1TaQ4ffod2SodIgEuOCXZHsgCRGVRO', 'ACTIVE', 'default', '2026-12-27 18:46:26.663984+00', '2026-12-27 18:46:29.780908+00', 'dd5dcaee-6c3d-4596-a0bf-5bc6d8321f4b'),
	('deployer', 'Upgrade', 'Test', 'deployer@example.com', '$2a$10$YRUF8M44yY5NyyL00tJu2OQplLEkD7BwWscmwlX5UueB3Z9oHcl0a', 'ACTIVE', 'default', '2026-12-27 18:46:29.931595+00', '2026-12-27 18:46:29.931595+00', '1f3f16af-1d0e-48a4-ba28-eba36cd69094'),
	('former-colleague', 'Upgrade', 'Test', 'former-colleague@example.com', '$2a$10$DSoM7L6fDMTp0ORFPPx/Q.nP862.gLl54H3sSUpwrx1BKf5NaSHuG', 'DISABLED', 'default', '2026-12-27 18:46:29.992078+00', '2026-12-27 18:46:29.998685+00', 'bdea82ea-a6fc-469d-9362-0ff995c2600b');


--
-- Name: audit_log_id_seq; Type: SEQUENCE SET; Schema: public; Owner: -
--

SELECT pg_catalog.setval('public.audit_log_id_seq', 43, true);


--
-- Name: cve_affected_products_id_seq; Type: SEQUENCE SET; Schema: public; Owner: -
--

SELECT pg_catalog.setval('public.cve_affected_products_id_seq', 1, false);


--
-- Name: firewall_violation_id_seq; Type: SEQUENCE SET; Schema: public; Owner: -
--

SELECT pg_catalog.setval('public.firewall_violation_id_seq', 1, true);


--
-- Name: nvd_firewall_blocks_id_seq; Type: SEQUENCE SET; Schema: public; Owner: -
--

SELECT pg_catalog.setval('public.nvd_firewall_blocks_id_seq', 1, false);


--
-- Name: nvd_firewall_whitelist_id_seq; Type: SEQUENCE SET; Schema: public; Owner: -
--

SELECT pg_catalog.setval('public.nvd_firewall_whitelist_id_seq', 1, false);


--
-- Name: advisory_affected advisory_affected_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.advisory_affected
    ADD CONSTRAINT advisory_affected_pkey PRIMARY KEY (id);


--
-- Name: advisory advisory_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.advisory
    ADD CONSTRAINT advisory_pkey PRIMARY KEY (id);


--
-- Name: advisory_sync_state advisory_sync_state_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.advisory_sync_state
    ADD CONSTRAINT advisory_sync_state_pkey PRIMARY KEY (source);


--
-- Name: anonymous_access_settings anonymous_access_settings_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.anonymous_access_settings
    ADD CONSTRAINT anonymous_access_settings_pkey PRIMARY KEY (id);


--
-- Name: assets assets_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.assets
    ADD CONSTRAINT assets_pkey PRIMARY KEY (id);


--
-- Name: assets assets_repository_id_path_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.assets
    ADD CONSTRAINT assets_repository_id_path_key UNIQUE (repository_id, path);


--
-- Name: audit_log audit_log_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.audit_log
    ADD CONSTRAINT audit_log_pkey PRIMARY KEY (id);


--
-- Name: blob_deletions blob_deletions_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.blob_deletions
    ADD CONSTRAINT blob_deletions_pkey PRIMARY KEY (blob_ref);


--
-- Name: blob_store_checks blob_store_checks_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.blob_store_checks
    ADD CONSTRAINT blob_store_checks_pkey PRIMARY KEY (blob_store_name);


--
-- Name: blob_stores blob_stores_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.blob_stores
    ADD CONSTRAINT blob_stores_pkey PRIMARY KEY (name);


--
-- Name: cleanup_policies cleanup_policies_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.cleanup_policies
    ADD CONSTRAINT cleanup_policies_pkey PRIMARY KEY (name);


--
-- Name: components components_coordinates_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.components
    ADD CONSTRAINT components_coordinates_key UNIQUE NULLS NOT DISTINCT (repository_id, namespace, name, version);


--
-- Name: components components_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.components
    ADD CONSTRAINT components_pkey PRIMARY KEY (id);


--
-- Name: cve_affected_products cve_affected_products_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.cve_affected_products
    ADD CONSTRAINT cve_affected_products_pkey PRIMARY KEY (id);


--
-- Name: cve_entries cve_entries_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.cve_entries
    ADD CONSTRAINT cve_entries_pkey PRIMARY KEY (cve_id);


--
-- Name: directory_roles directory_roles_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.directory_roles
    ADD CONSTRAINT directory_roles_pkey PRIMARY KEY (user_id, role_id);


--
-- Name: firewall_component_facts firewall_component_facts_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.firewall_component_facts
    ADD CONSTRAINT firewall_component_facts_pkey PRIMARY KEY (purl);


--
-- Name: firewall_enforcement_settings firewall_enforcement_settings_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.firewall_enforcement_settings
    ADD CONSTRAINT firewall_enforcement_settings_pkey PRIMARY KEY (id);


--
-- Name: firewall_exemption firewall_exemption_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.firewall_exemption
    ADD CONSTRAINT firewall_exemption_pkey PRIMARY KEY (id);


--
-- Name: firewall_policy firewall_policy_name_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.firewall_policy
    ADD CONSTRAINT firewall_policy_name_key UNIQUE (name);


--
-- Name: firewall_policy firewall_policy_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.firewall_policy
    ADD CONSTRAINT firewall_policy_pkey PRIMARY KEY (id);


--
-- Name: firewall_policy_rule firewall_policy_rule_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.firewall_policy_rule
    ADD CONSTRAINT firewall_policy_rule_pkey PRIMARY KEY (id);


--
-- Name: firewall_quarantine firewall_quarantine_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.firewall_quarantine
    ADD CONSTRAINT firewall_quarantine_pkey PRIMARY KEY (id);


--
-- Name: firewall_quarantine firewall_quarantine_unique_component; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.firewall_quarantine
    ADD CONSTRAINT firewall_quarantine_unique_component UNIQUE (repository_id, component_key);


--
-- Name: firewall_repository_config firewall_repository_config_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.firewall_repository_config
    ADD CONSTRAINT firewall_repository_config_pkey PRIMARY KEY (repository_id);


--
-- Name: firewall_violation firewall_violation_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.firewall_violation
    ADD CONSTRAINT firewall_violation_pkey PRIMARY KEY (id);


--
-- Name: flyway_schema_history flyway_schema_history_pk; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.flyway_schema_history
    ADD CONSTRAINT flyway_schema_history_pk PRIMARY KEY (installed_rank);


--
-- Name: group_members group_members_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.group_members
    ADD CONSTRAINT group_members_pkey PRIMARY KEY (group_repo_id, member_repo_id);


--
-- Name: instance_secrets instance_secrets_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.instance_secrets
    ADD CONSTRAINT instance_secrets_pkey PRIMARY KEY (name);


--
-- Name: known_logins known_logins_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.known_logins
    ADD CONSTRAINT known_logins_pkey PRIMARY KEY (user_id, address);


--
-- Name: ldap_servers ldap_servers_name_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.ldap_servers
    ADD CONSTRAINT ldap_servers_name_key UNIQUE (name);


--
-- Name: ldap_servers ldap_servers_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.ldap_servers
    ADD CONSTRAINT ldap_servers_pkey PRIMARY KEY (id);


--
-- Name: negative_cache negative_cache_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.negative_cache
    ADD CONSTRAINT negative_cache_pkey PRIMARY KEY (repository_id, path);


--
-- Name: network_settings network_settings_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.network_settings
    ADD CONSTRAINT network_settings_pkey PRIMARY KEY (id);


--
-- Name: npm_dist_tags npm_dist_tags_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.npm_dist_tags
    ADD CONSTRAINT npm_dist_tags_pkey PRIMARY KEY (repository_id, package_name, tag);


--
-- Name: nvd_firewall_blocks nvd_firewall_blocks_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.nvd_firewall_blocks
    ADD CONSTRAINT nvd_firewall_blocks_pkey PRIMARY KEY (id);


--
-- Name: nvd_firewall_settings nvd_firewall_settings_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.nvd_firewall_settings
    ADD CONSTRAINT nvd_firewall_settings_pkey PRIMARY KEY (id);


--
-- Name: nvd_firewall_whitelist nvd_firewall_whitelist_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.nvd_firewall_whitelist
    ADD CONSTRAINT nvd_firewall_whitelist_pkey PRIMARY KEY (id);


--
-- Name: nvd_sync_state nvd_sync_state_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.nvd_sync_state
    ADD CONSTRAINT nvd_sync_state_pkey PRIMARY KEY (id);


--
-- Name: nvd_firewall_whitelist nvd_whitelist_unique; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.nvd_firewall_whitelist
    ADD CONSTRAINT nvd_whitelist_unique UNIQUE (entry_type, value);


--
-- Name: outbound_proxy_settings outbound_proxy_settings_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.outbound_proxy_settings
    ADD CONSTRAINT outbound_proxy_settings_pkey PRIMARY KEY (id);


--
-- Name: privileges privileges_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.privileges
    ADD CONSTRAINT privileges_pkey PRIMARY KEY (name);


--
-- Name: repositories repositories_name_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.repositories
    ADD CONSTRAINT repositories_name_key UNIQUE (name);


--
-- Name: repositories repositories_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.repositories
    ADD CONSTRAINT repositories_pkey PRIMARY KEY (id);


--
-- Name: repository_cleanup_policies repository_cleanup_policies_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.repository_cleanup_policies
    ADD CONSTRAINT repository_cleanup_policies_pkey PRIMARY KEY (repository_id, policy_name);


--
-- Name: repository_permission_settings repository_permission_settings_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.repository_permission_settings
    ADD CONSTRAINT repository_permission_settings_pkey PRIMARY KEY (id);


--
-- Name: role_privileges role_privileges_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.role_privileges
    ADD CONSTRAINT role_privileges_pkey PRIMARY KEY (role_id, privilege_name);


--
-- Name: role_roles role_roles_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.role_roles
    ADD CONSTRAINT role_roles_pkey PRIMARY KEY (parent_role_id, child_role_id);


--
-- Name: roles roles_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.roles
    ADD CONSTRAINT roles_pkey PRIMARY KEY (id);


--
-- Name: routing_rules routing_rules_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.routing_rules
    ADD CONSTRAINT routing_rules_pkey PRIMARY KEY (name);


--
-- Name: scheduled_tasks scheduled_tasks_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.scheduled_tasks
    ADD CONSTRAINT scheduled_tasks_pkey PRIMARY KEY (id);


--
-- Name: ssl_certificates ssl_certificates_fingerprint_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.ssl_certificates
    ADD CONSTRAINT ssl_certificates_fingerprint_key UNIQUE (fingerprint);


--
-- Name: ssl_certificates ssl_certificates_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.ssl_certificates
    ADD CONSTRAINT ssl_certificates_pkey PRIMARY KEY (id);


--
-- Name: user_roles user_roles_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.user_roles
    ADD CONSTRAINT user_roles_pkey PRIMARY KEY (user_id, role_id);


--
-- Name: users users_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.users
    ADD CONSTRAINT users_pkey PRIMARY KEY (user_id);


--
-- Name: flyway_schema_history_s_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX flyway_schema_history_s_idx ON public.flyway_schema_history USING btree (success);


--
-- Name: idx_advisory_affected_advisory; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_advisory_affected_advisory ON public.advisory_affected USING btree (advisory_id);


--
-- Name: idx_advisory_affected_purl; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_advisory_affected_purl ON public.advisory_affected USING btree (purl_type, purl_namespace, purl_name);


--
-- Name: idx_advisory_affected_purl_name; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_advisory_affected_purl_name ON public.advisory_affected USING btree (purl_type, purl_name);


--
-- Name: idx_advisory_modified; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_advisory_modified ON public.advisory USING btree (modified);


--
-- Name: idx_advisory_severity; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_advisory_severity ON public.advisory USING btree (severity);


--
-- Name: idx_advisory_source; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_advisory_source ON public.advisory USING btree (source);


--
-- Name: idx_assets_blob_ref; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_assets_blob_ref ON public.assets USING btree (blob_ref);


--
-- Name: idx_assets_checksum_sha1; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_assets_checksum_sha1 ON public.assets USING btree (checksum_sha1);


--
-- Name: idx_assets_checksum_sha256; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_assets_checksum_sha256 ON public.assets USING btree (checksum_sha256);


--
-- Name: idx_assets_component; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_assets_component ON public.assets USING btree (component_id);


--
-- Name: idx_assets_last_downloaded; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_assets_last_downloaded ON public.assets USING btree (last_downloaded);


--
-- Name: idx_assets_path; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_assets_path ON public.assets USING btree (path);


--
-- Name: idx_assets_repo; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_assets_repo ON public.assets USING btree (repository_id);


--
-- Name: idx_assets_repo_path; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_assets_repo_path ON public.assets USING btree (repository_id, path);


--
-- Name: idx_audit_log_action; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_audit_log_action ON public.audit_log USING btree (action);


--
-- Name: idx_audit_log_repository; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_audit_log_repository ON public.audit_log USING btree (repository);


--
-- Name: idx_audit_log_timestamp; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_audit_log_timestamp ON public.audit_log USING btree ("timestamp");


--
-- Name: idx_audit_log_user; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_audit_log_user ON public.audit_log USING btree (user_id);


--
-- Name: idx_blob_deletions_marked_at; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_blob_deletions_marked_at ON public.blob_deletions USING btree (marked_at);


--
-- Name: idx_components_format; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_components_format ON public.components USING btree (format);


--
-- Name: idx_components_name; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_components_name ON public.components USING btree (name);


--
-- Name: idx_components_name_trgm; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_components_name_trgm ON public.components USING gin (name public.gin_trgm_ops);


--
-- Name: idx_components_namespace_name; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_components_namespace_name ON public.components USING btree (namespace, name);


--
-- Name: idx_components_repo; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_components_repo ON public.components USING btree (repository_id);


--
-- Name: idx_cve_last_modified; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_cve_last_modified ON public.cve_entries USING btree (last_modified);


--
-- Name: idx_cve_product; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_cve_product ON public.cve_affected_products USING btree (product);


--
-- Name: idx_cve_product_cve; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_cve_product_cve ON public.cve_affected_products USING btree (cve_id);


--
-- Name: idx_cve_score; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_cve_score ON public.cve_entries USING btree (cvss_score);


--
-- Name: idx_firewall_component_facts_pending; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_firewall_component_facts_pending ON public.firewall_component_facts USING btree (created_at) WHERE ((state)::text = ANY ((ARRAY['UNKNOWN'::character varying, 'PENDING'::character varying])::text[]));


--
-- Name: idx_firewall_component_facts_type_state; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_firewall_component_facts_type_state ON public.firewall_component_facts USING btree (purl_type, state);


--
-- Name: idx_firewall_exemption_expiry; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_firewall_exemption_expiry ON public.firewall_exemption USING btree (expires_at) WHERE (((state)::text = 'APPROVED'::text) AND (expires_at IS NOT NULL));


--
-- Name: idx_firewall_exemption_lookup; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_firewall_exemption_lookup ON public.firewall_exemption USING btree (component_key, repository_id) WHERE ((state)::text = 'APPROVED'::text);


--
-- Name: idx_firewall_exemption_repository; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_firewall_exemption_repository ON public.firewall_exemption USING btree (repository_id);


--
-- Name: idx_firewall_exemption_state; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_firewall_exemption_state ON public.firewall_exemption USING btree (state, requested_at DESC);


--
-- Name: idx_firewall_policy_rule_policy; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_firewall_policy_rule_policy ON public.firewall_policy_rule USING btree (policy_id);


--
-- Name: idx_firewall_policy_single_default; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX idx_firewall_policy_single_default ON public.firewall_policy USING btree (is_default) WHERE is_default;


--
-- Name: idx_firewall_quarantine_due; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_firewall_quarantine_due ON public.firewall_quarantine USING btree (next_evaluation_at) WHERE ((state)::text = 'QUARANTINED'::text);


--
-- Name: idx_firewall_quarantine_repository; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_firewall_quarantine_repository ON public.firewall_quarantine USING btree (repository_id, state);


--
-- Name: idx_firewall_quarantine_state; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_firewall_quarantine_state ON public.firewall_quarantine USING btree (state, first_seen DESC);


--
-- Name: idx_firewall_repository_config_policy; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_firewall_repository_config_policy ON public.firewall_repository_config USING btree (policy_id);


--
-- Name: idx_firewall_violation_occurred_at; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_firewall_violation_occurred_at ON public.firewall_violation USING btree (occurred_at DESC);


--
-- Name: idx_firewall_violation_policy; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_firewall_violation_policy ON public.firewall_violation USING btree (policy_id);


--
-- Name: idx_firewall_violation_purl; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_firewall_violation_purl ON public.firewall_violation USING btree (purl);


--
-- Name: idx_firewall_violation_repository; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_firewall_violation_repository ON public.firewall_violation USING btree (repository_id);


--
-- Name: idx_group_members_group; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_group_members_group ON public.group_members USING btree (group_repo_id);


--
-- Name: idx_known_logins_account; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_known_logins_account ON public.known_logins USING btree (lower((user_id)::text), address);


--
-- Name: idx_known_logins_last_login; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_known_logins_last_login ON public.known_logins USING btree (last_login);


--
-- Name: idx_ldap_servers_enabled; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_ldap_servers_enabled ON public.ldap_servers USING btree (enabled);


--
-- Name: idx_ldap_servers_sort_order; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_ldap_servers_sort_order ON public.ldap_servers USING btree (sort_order);


--
-- Name: idx_negative_cache_expires; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_negative_cache_expires ON public.negative_cache USING btree (expires_at);


--
-- Name: idx_npm_dist_tags_component; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_npm_dist_tags_component ON public.npm_dist_tags USING btree (component_id);


--
-- Name: idx_nvd_blocks_timestamp; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_nvd_blocks_timestamp ON public.nvd_firewall_blocks USING btree ("timestamp" DESC);


--
-- Name: idx_nvd_whitelist_type_value; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_nvd_whitelist_type_value ON public.nvd_firewall_whitelist USING btree (entry_type, value);


--
-- Name: idx_repositories_format; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_repositories_format ON public.repositories USING btree (format);


--
-- Name: idx_repositories_type; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_repositories_type ON public.repositories USING btree (type);


--
-- Name: uq_scheduled_tasks_active_type; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX uq_scheduled_tasks_active_type ON public.scheduled_tasks USING btree (type) WHERE ((current_state)::text <> 'WAITING'::text);


--
-- Name: assets assets_blob_replaced; Type: TRIGGER; Schema: public; Owner: -
--

CREATE TRIGGER assets_blob_replaced AFTER UPDATE OF blob_ref ON public.assets FOR EACH ROW WHEN (((old.blob_ref IS NOT NULL) AND ((old.blob_ref)::text IS DISTINCT FROM (new.blob_ref)::text))) EXECUTE FUNCTION public.mark_replaced_blob();


--
-- Name: assets assets_deleted; Type: TRIGGER; Schema: public; Owner: -
--

CREATE TRIGGER assets_deleted AFTER DELETE ON public.assets REFERENCING OLD TABLE AS deleted_assets FOR EACH STATEMENT EXECUTE FUNCTION public.mark_blobs_of_deleted_assets();


--
-- Name: advisory_affected advisory_affected_advisory_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.advisory_affected
    ADD CONSTRAINT advisory_affected_advisory_id_fkey FOREIGN KEY (advisory_id) REFERENCES public.advisory(id) ON DELETE CASCADE;


--
-- Name: assets assets_component_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.assets
    ADD CONSTRAINT assets_component_id_fkey FOREIGN KEY (component_id) REFERENCES public.components(id) ON DELETE SET NULL;


--
-- Name: assets assets_repository_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.assets
    ADD CONSTRAINT assets_repository_id_fkey FOREIGN KEY (repository_id) REFERENCES public.repositories(id) ON DELETE CASCADE;


--
-- Name: blob_store_checks blob_store_checks_blob_store_name_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.blob_store_checks
    ADD CONSTRAINT blob_store_checks_blob_store_name_fkey FOREIGN KEY (blob_store_name) REFERENCES public.blob_stores(name) ON DELETE CASCADE;


--
-- Name: components components_repository_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.components
    ADD CONSTRAINT components_repository_id_fkey FOREIGN KEY (repository_id) REFERENCES public.repositories(id) ON DELETE CASCADE;


--
-- Name: cve_affected_products cve_affected_products_cve_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.cve_affected_products
    ADD CONSTRAINT cve_affected_products_cve_id_fkey FOREIGN KEY (cve_id) REFERENCES public.cve_entries(cve_id) ON DELETE CASCADE;


--
-- Name: directory_roles directory_roles_role_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.directory_roles
    ADD CONSTRAINT directory_roles_role_id_fkey FOREIGN KEY (role_id) REFERENCES public.roles(id) ON DELETE CASCADE;


--
-- Name: directory_roles directory_roles_user_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.directory_roles
    ADD CONSTRAINT directory_roles_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(user_id) ON DELETE CASCADE;


--
-- Name: firewall_exemption firewall_exemption_repository_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.firewall_exemption
    ADD CONSTRAINT firewall_exemption_repository_id_fkey FOREIGN KEY (repository_id) REFERENCES public.repositories(id) ON DELETE CASCADE;


--
-- Name: firewall_policy_rule firewall_policy_rule_policy_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.firewall_policy_rule
    ADD CONSTRAINT firewall_policy_rule_policy_id_fkey FOREIGN KEY (policy_id) REFERENCES public.firewall_policy(id) ON DELETE CASCADE;


--
-- Name: firewall_quarantine firewall_quarantine_component_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.firewall_quarantine
    ADD CONSTRAINT firewall_quarantine_component_id_fkey FOREIGN KEY (component_id) REFERENCES public.components(id) ON DELETE SET NULL;


--
-- Name: firewall_quarantine firewall_quarantine_exemption_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.firewall_quarantine
    ADD CONSTRAINT firewall_quarantine_exemption_id_fkey FOREIGN KEY (exemption_id) REFERENCES public.firewall_exemption(id) ON DELETE SET NULL;


--
-- Name: firewall_quarantine firewall_quarantine_policy_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.firewall_quarantine
    ADD CONSTRAINT firewall_quarantine_policy_id_fkey FOREIGN KEY (policy_id) REFERENCES public.firewall_policy(id) ON DELETE SET NULL;


--
-- Name: firewall_quarantine firewall_quarantine_repository_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.firewall_quarantine
    ADD CONSTRAINT firewall_quarantine_repository_id_fkey FOREIGN KEY (repository_id) REFERENCES public.repositories(id) ON DELETE CASCADE;


--
-- Name: firewall_repository_config firewall_repository_config_policy_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.firewall_repository_config
    ADD CONSTRAINT firewall_repository_config_policy_id_fkey FOREIGN KEY (policy_id) REFERENCES public.firewall_policy(id) ON DELETE SET NULL;


--
-- Name: firewall_repository_config firewall_repository_config_repository_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.firewall_repository_config
    ADD CONSTRAINT firewall_repository_config_repository_id_fkey FOREIGN KEY (repository_id) REFERENCES public.repositories(id) ON DELETE CASCADE;


--
-- Name: firewall_violation firewall_violation_policy_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.firewall_violation
    ADD CONSTRAINT firewall_violation_policy_id_fkey FOREIGN KEY (policy_id) REFERENCES public.firewall_policy(id) ON DELETE SET NULL;


--
-- Name: firewall_violation firewall_violation_repository_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.firewall_violation
    ADD CONSTRAINT firewall_violation_repository_id_fkey FOREIGN KEY (repository_id) REFERENCES public.repositories(id) ON DELETE SET NULL;


--
-- Name: group_members group_members_group_repo_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.group_members
    ADD CONSTRAINT group_members_group_repo_id_fkey FOREIGN KEY (group_repo_id) REFERENCES public.repositories(id) ON DELETE CASCADE;


--
-- Name: group_members group_members_member_repo_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.group_members
    ADD CONSTRAINT group_members_member_repo_id_fkey FOREIGN KEY (member_repo_id) REFERENCES public.repositories(id) ON DELETE CASCADE;


--
-- Name: known_logins known_logins_user_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.known_logins
    ADD CONSTRAINT known_logins_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(user_id) ON DELETE CASCADE;


--
-- Name: negative_cache negative_cache_repository_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.negative_cache
    ADD CONSTRAINT negative_cache_repository_id_fkey FOREIGN KEY (repository_id) REFERENCES public.repositories(id) ON DELETE CASCADE;


--
-- Name: npm_dist_tags npm_dist_tags_component_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.npm_dist_tags
    ADD CONSTRAINT npm_dist_tags_component_id_fkey FOREIGN KEY (component_id) REFERENCES public.components(id) ON DELETE CASCADE;


--
-- Name: npm_dist_tags npm_dist_tags_repository_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.npm_dist_tags
    ADD CONSTRAINT npm_dist_tags_repository_id_fkey FOREIGN KEY (repository_id) REFERENCES public.repositories(id) ON DELETE CASCADE;


--
-- Name: repositories repositories_blob_store_name_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.repositories
    ADD CONSTRAINT repositories_blob_store_name_fkey FOREIGN KEY (blob_store_name) REFERENCES public.blob_stores(name);


--
-- Name: repository_cleanup_policies repository_cleanup_policies_policy_name_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.repository_cleanup_policies
    ADD CONSTRAINT repository_cleanup_policies_policy_name_fkey FOREIGN KEY (policy_name) REFERENCES public.cleanup_policies(name) ON DELETE CASCADE;


--
-- Name: repository_cleanup_policies repository_cleanup_policies_repository_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.repository_cleanup_policies
    ADD CONSTRAINT repository_cleanup_policies_repository_id_fkey FOREIGN KEY (repository_id) REFERENCES public.repositories(id) ON DELETE CASCADE;


--
-- Name: role_privileges role_privileges_role_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.role_privileges
    ADD CONSTRAINT role_privileges_role_id_fkey FOREIGN KEY (role_id) REFERENCES public.roles(id) ON DELETE CASCADE;


--
-- Name: role_roles role_roles_child_role_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.role_roles
    ADD CONSTRAINT role_roles_child_role_id_fkey FOREIGN KEY (child_role_id) REFERENCES public.roles(id) ON DELETE CASCADE;


--
-- Name: role_roles role_roles_parent_role_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.role_roles
    ADD CONSTRAINT role_roles_parent_role_id_fkey FOREIGN KEY (parent_role_id) REFERENCES public.roles(id) ON DELETE CASCADE;


--
-- Name: user_roles user_roles_role_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.user_roles
    ADD CONSTRAINT user_roles_role_id_fkey FOREIGN KEY (role_id) REFERENCES public.roles(id) ON DELETE CASCADE;


--
-- Name: user_roles user_roles_user_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.user_roles
    ADD CONSTRAINT user_roles_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.users(user_id) ON DELETE CASCADE;


--
-- PostgreSQL database dump complete
--


