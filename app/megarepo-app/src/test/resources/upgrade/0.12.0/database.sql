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
	('8d571734-0abb-40fd-a6c0-0062b2976e28', '36038109-de16-45bc-be65-832537fe7f3b', '47a1431f-b197-4d0b-bce2-73b69b6a0e64', 'nuget', 'v3-flatcontainer/upgrade.library/1.0.0/upgrade.library.nuspec', 'nuget-hosted@vol-828/chap-927/5c76af83-7fcd-4cf7-ad9d-dc707fa38541', 'application/xml', 245, '219bf8c11e30a5fd502e91cf78417d7c', 'b2f88df20b0dc40a5439fcc2f027690b3272218a', '282f09924e085752f5e50f932c3999bad88cd212b01f42c27dd6a8e0b061a2ca', 'c2203b2593299a725a1a5ae9009e4e6c7756d897a2d21e5e058bc7dec4e5c91b950ded97578771e4af8bd7f4b6221c6ecd486a43a5db54e18bfa0254033ce5d7', false, NULL, '2026-12-27 18:52:53.444916+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 18:52:53.444916+00', '2026-12-27 18:52:53.444916+00'),
	('000cad92-cf6e-43f6-a51c-f6b87f1147d4', '1891274b-9579-487d-9e23-64552219296b', 'f6ece033-4e41-42fe-a8cc-789a463e81d6', 'maven2', 'com/example/upgrade/library/1.0.0/library-1.0.0.pom', 'maven-releases@vol-653/chap-074/6455e717-f3cf-435d-a60d-2608df979ce6', 'application/xml', 189, '72255956eda78fe9aecafac55f6db8ab', '8ef02caffdffba9327f45d2c486e1de0b4f97a4c', '518d3cdd9315154a5afd78343ffcda000d74d175bff7dc4a348f1bc99bd85f96', '8a0f2086aa8e364db2057e5c67e9c7a0b35d39fe40e372ad28b63ba6d98c13bf05034bf89789027168a4a9bdb583ea327d430b190e682813380166074cd08d54', false, '2026-12-27 18:52:54.321179+00', '2026-12-27 18:52:53.300675+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 18:52:53.300675+00', '2026-12-27 18:52:53.300675+00'),
	('0468ca75-2fc1-46df-8489-6338bccebcfc', 'ccc27aea-ca6e-47d8-b66d-708097846169', 'd0bc60bb-7a30-4419-93e3-d97f6730a8ba', 'maven2', 'com/example/upgrade/library/1.1.0-SNAPSHOT/library-1.1.0-20260101.120000-1.jar', 'maven-snapshots@vol-852/chap-945/dd052b02-2b56-465f-80ae-e173db9cd54e', 'application/octet-stream', 275, 'c29398874c3417c02086ecabf1b51e36', 'b8f08b534232f68213d4a3b14fc3f6497763aab1', 'ac3f6aee59b1869baf025e77302302aaa803c8db27ca34e8f685933618bcff3d', '71a13f50ad2bb0eb2fa4747a8ce8cac3e5e379437c3ba38630403eac2b2567902172da349a468aa5e4bd1284dc2b4d976f15af18e308585b39a5117ccab93e8d', false, '2026-12-27 18:52:54.321689+00', '2026-12-27 18:52:53.313794+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 18:52:53.313794+00', '2026-12-27 18:52:53.313794+00'),
	('577f7882-6dc2-4d91-932d-d5b44fba787b', 'ccc27aea-ca6e-47d8-b66d-708097846169', 'd0bc60bb-7a30-4419-93e3-d97f6730a8ba', 'maven2', 'com/example/upgrade/library/1.1.0-SNAPSHOT/library-1.1.0-20260101.120000-1.pom', 'maven-snapshots@vol-852/chap-945/61fb848d-3c60-45bd-84c4-316642b169e1', 'application/xml', 198, '2dbbe998b4d8f86b97e185513495a6ed', '6d9ebc9945db26667eb55f38a542931d8b9dffe6', 'cbe2cb98fdcb4bfb2b8429db85688dcaf3c27db64f3d31722027595386889655', 'cc13cb4d01a2e2e9535f73c17f4906dc3fa255e25806f31ba309721685ab7f7285c38a36736b57c285a5d9d37a06cd99237c8644a8a463e034cd2df44de9081f', false, '2026-12-27 18:52:54.323334+00', '2026-12-27 18:52:53.322845+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 18:52:53.322845+00', '2026-12-27 18:52:53.322845+00'),
	('26c8fa4e-5e58-4186-9926-94c08d2558d0', '5c7e92cc-5de7-4433-9f97-557431b1ce70', '27c43635-7ff3-40ea-bbf8-91ee491a85f0', 'maven2', 'com/example/upgrade/library/2.0.0/library-2.0.0.jar', 'team@vol-361/chap-393/8ebb0aab-d6a5-4150-98f3-92d4e312e373', 'application/octet-stream', 266, 'acc37315fc8e18362ef116bafa60ec4e', '5ae8e2ebd4a46e753c55603da6957b143e3732bf', '0207e10831351a4832dd8e3ca832227453d868ba43481ddab2fd083d3583fc53', '180000ec6f6d035b40c821547ad52e9f2d516bc9329181c39b5dcb929bd6a6214c1e114ae7871170cf9f83b0e97c615d7b5e0b7641c69174949680de27c9a09c', false, '2026-12-27 18:52:54.325108+00', '2026-12-27 18:52:53.335789+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 18:52:53.335789+00', '2026-12-27 18:52:53.335789+00'),
	('2f85113e-06a8-4b38-9aca-a03c1d41e40d', '5c7e92cc-5de7-4433-9f97-557431b1ce70', '27c43635-7ff3-40ea-bbf8-91ee491a85f0', 'maven2', 'com/example/upgrade/library/2.0.0/library-2.0.0.pom', 'team@vol-361/chap-393/fa1f1680-4fe6-4148-8aac-93d7ec7bca22', 'application/xml', 189, '7fc583362bdd7d83e2f4ff097c3a8305', 'dc7a950a26d2b7daf49d6ae0ec375a35f0c5500f', '0318f77664761d84144bd9445518e8ed414dda22ff655a48b55f768718b3a5a0', '4d767eb461e61684593f6e1c5c6bbe64b666ff251138bb5d8365c9400f8f83c9238e7b5c70298b97e389c495920f2d341f7e97f90b3efef93c177950a6707df9', false, '2026-12-27 18:52:54.326659+00', '2026-12-27 18:52:53.343706+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 18:52:53.343706+00', '2026-12-27 18:52:53.343706+00'),
	('8bb9a448-3134-4485-a092-80140525826c', '621f1eab-495d-458d-bb97-68218642b9f1', '2620f2a9-8153-4f26-ba79-ad03361a7c9b', 'npm', '-/upgrade-library-1.0.0.tgz', 'npm-hosted@vol-98/chap-528/8d1f4da1-80fb-404b-a3be-c9821ff3fa06', 'application/gzip', 206, '802d31581a1539311ae6a256e4edbf60', '5b2198d4daa47fe3bfaa3e4715eddafa63eef93e', '9c58566ec023adbe0bf488026c4fc3d69b7ee04bbfb29937bc3a3d6014c9661b', 'f9eabfb02fa2fa2fcd8bc416a85b11bddfff585919d87fa5b98d23bcd5c875cb87226dc71bf20fd57bf7f6e2f9964e7d62d939950caee7f213f868f8515758d0', false, '2026-12-27 18:52:54.331609+00', '2026-12-27 18:52:53.363792+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 18:52:53.363792+00', '2026-12-27 18:52:53.363792+00'),
	('55fb57db-1ac2-4073-a741-a76b4ba7699f', '621f1eab-495d-458d-bb97-68218642b9f1', '3a23c290-3168-4afc-80bf-29848a98c0d5', 'npm', '-/upgrade-library-1.1.0.tgz', 'npm-hosted@vol-98/chap-528/cbe6ae8c-22a8-4970-a29e-96b7e126dea4', 'application/gzip', 206, 'fd247437af82c8e1439fe68fc2c7fb3d', '4cf40e119ed85ebbef56a9a66e54b680153f9331', 'a254bf27c66b38c19e5926f5cff7752d8ca7c4d8aa806fab8f3f7d968b318357', 'de4dfc2f8013146887d2421023e662a895b805f99a40847368c1bc9db67bf79c562bdb3c9a3f0cf4a34c09da826824a99c8fc082eaecc0f362c9391108b02d03', false, '2026-12-27 18:52:54.333226+00', '2026-12-27 18:52:53.383706+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 18:52:53.383706+00', '2026-12-27 18:52:53.383706+00'),
	('9b4759f6-9ad6-4871-bd2b-20411d037c13', '621f1eab-495d-458d-bb97-68218642b9f1', '3bf07b8c-bb75-41fc-b9f6-4ad9ba72b663', 'npm', '@upgrade/scoped/-/scoped-1.0.0.tgz', 'npm-hosted@vol-98/chap-528/e4047163-e9d6-43f3-bc44-7931737992a6', 'application/gzip', 206, '288f5d3ab2ad70686bb0c19a34ffd201', '72c7034385ca3ba52f3a1f838bed3c102107aa1d', '66d5e276325662df8ad8d6ca699552689d75d8b99778d1b07bd8b5591b0bb7b7', '56ac3f56f04a6d72ab949f8779025d3b4032d20b395c09b5fa77e226f61f19f88b35cafab260fe1c27b518714b8c84f921679386c383a27afeb03c8e442c10aa', false, '2026-12-27 18:52:54.334829+00', '2026-12-27 18:52:53.398363+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 18:52:53.398363+00', '2026-12-27 18:52:53.398363+00'),
	('532842d1-c1ed-491f-9b5d-1579990edf35', '9f2713cc-0c13-43c0-8fbb-c83a51e9a152', 'bd706dcc-12d9-4242-bb60-cb7d4858d6d3', 'pypi', 'packages/upgrade_library-1.0.0-py3-none-any.whl', 'pypi-hosted@vol-503/chap-286/495cecde-e804-4777-9dd7-91393985ced9', 'application/octet-stream', 367, 'bbca5a4e3b571e4f5591003cbe4af6a5', 'bf2675ddd6fb282a519d433cf2aca506f68f2304', 'c94d409dd1798f1f56418239152657d8a51036651c0830eae0c044e90eaa1f2f', '3d5526860cd2742afac5fd0cc49a301d9d8a098be4da979b93ea121e3d6969ba99c5a1161da232e867816c6a8a7c9dbde9f3588fa856b43d9b9a483bb55a64e4', false, '2026-12-27 18:52:54.336932+00', '2026-12-27 18:52:53.420735+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 18:52:53.420735+00', '2026-12-27 18:52:53.420735+00'),
	('eddf8f84-4bfa-462d-8803-090e90893750', '36038109-de16-45bc-be65-832537fe7f3b', '47a1431f-b197-4d0b-bce2-73b69b6a0e64', 'nuget', 'v3-flatcontainer/upgrade.library/1.0.0/upgrade.library.1.0.0.nupkg', 'nuget-hosted@vol-828/chap-927/c0fa0e96-1de5-4a9a-ab0d-b9e46dc3dee4', 'application/zip', 507, 'e980e1b83e2815b14b62e86a9755e6f4', '9c38fc95add2f835c7d5d5f2b16dda072ae6ca45', '7bdb1f2754d03884c6340287b3430040ed1a0c7ef4242456bf13dfd7765445d1', '546d1e30d6340947c5a869c133c10d07151e100cb3426142295f02c31f2a7a1eed74fccd4dbddb06d1085e272cfc48dad3165649312e8cddf104e38758483102', false, '2026-12-27 18:52:54.339134+00', '2026-12-27 18:52:53.444916+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 18:52:53.444916+00', '2026-12-27 18:52:53.444916+00'),
	('032f0625-c492-40a4-a142-8a3fcc859e1a', '2f1eb830-c79c-4245-84ea-0f52e57ec334', '60852ecf-02ff-4ddd-ade3-71ec0b83e379', 'raw', 'docs/every-byte.bin', 'team@vol-361/chap-393/ad7906f6-9c71-45b0-a990-d1d8af74372e', 'application/octet-stream', 256, 'e2c865db4162bed963bfaa9ef6ac18f0', '4916d6bdb7f78e6803698cab32d1586ea457dfc8', '40aff2e9d2d8922e47afd4648e6967497158785fbd1da870e7110266bf944880', '1e7b80bc8edc552c8feeb2780e111477e5bc70465fac1a77b29b35980c3f0ce4a036a6c9462036824bd56801e62af7e9feba5c22ed8a5af877bf7de117dcac6d', false, '2026-12-27 18:52:54.341234+00', '2026-12-27 18:52:53.454139+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 18:52:53.454139+00', '2026-12-27 18:52:53.454139+00'),
	('91c345e2-aa31-43dc-9686-ae2019446092', 'b05baf91-e66d-464f-8b83-81852157d2b5', '66ae19f4-27b7-4eab-83b1-1d4110f66b6f', 'raw', 'hello.txt', 'raw-hosted@vol-976/chap-875/bfbef259-12c5-4947-94fd-2242e0c261d0', 'text/plain', 30, '1f2fde9fa86c855915c5d5635bb4f1d7', 'e53a400df6b92b2813aed3f47560803cb253b12e', '958c0c961c4931801379eb9f4b0b6a2ea8ca0a1a9949d1ab210854d732910e55', '532981ccc142be732502929ad55aedc117471105c7775f1566b2fb0493574c9924cd4831699dfa3de1dc22ffb61bc8b2f9b81fd40931a27ebad30143e5d91bd2', false, '2026-12-27 18:52:54.343366+00', '2026-12-27 18:52:53.465901+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 18:52:53.465901+00', '2026-12-27 18:52:53.465901+00'),
	('31412919-492c-49fa-bec6-2bc4ae2209ff', 'b28c5722-dab7-441f-b4f6-b427be841121', NULL, 'docker', 'v2/team/app/blobs/sha256:519bbf4427ce65cd05f107f39ad9b781e44ef756339f8343303f898f41e110d0', 'docker-hosted@vol-652/chap-901/fca7b24e-a4cc-458c-b90f-af1137d4aba2', 'application/octet-stream', 86, NULL, NULL, '519bbf4427ce65cd05f107f39ad9b781e44ef756339f8343303f898f41e110d0', NULL, false, NULL, '2026-12-27 18:52:53.482149+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 18:52:53.482149+00', '2026-12-27 18:52:53.499407+00'),
	('d6561b83-b76f-4076-81b1-41c8a76be354', 'b28c5722-dab7-441f-b4f6-b427be841121', NULL, 'docker', 'v2/team/app/blobs/sha256:2cff7a4fc3d2632de21d82d1c42a71e2b54a35378893d627e0a197c789d338a6', 'docker-hosted@vol-652/chap-901/ec64801e-65d9-4d89-869f-d5dd59955c15', 'application/octet-stream', 108, NULL, NULL, '2cff7a4fc3d2632de21d82d1c42a71e2b54a35378893d627e0a197c789d338a6', NULL, false, NULL, '2026-12-27 18:52:53.491869+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 18:52:53.491869+00', '2026-12-27 18:52:53.499407+00'),
	('5137fe61-4cce-424c-8248-34f2df75fe94', '1891274b-9579-487d-9e23-64552219296b', 'f6ece033-4e41-42fe-a8cc-789a463e81d6', 'maven2', 'com/example/upgrade/library/1.0.0/library-1.0.0.jar', 'maven-releases@vol-653/chap-074/044a650f-a676-4e6d-a247-0ce13b7d5e4c', 'application/octet-stream', 266, '530541ffe033805c3e735cbc1970d1e9', 'd203f39514bdb332e382e4b508ed59a2387cddb7', 'b7b6060b3b801e0130da7d4b19aa79ffc07f34156f34e81b2b97d68c26a9e19d', '7697c8d9eb7f8f929e17d3e393d527683ada7c83ced367c88b8efc10f41551898a60f8c5cf101f49c0b43752bc60471d9ece7d9b156b417340d25d16b93c1cd7', false, '2026-12-27 18:52:54.317895+00', '2026-12-27 18:52:53.288358+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 18:52:53.288358+00', '2026-12-27 18:52:53.288358+00'),
	('8a054292-2b6a-4445-96a3-cb1531db3682', 'b28c5722-dab7-441f-b4f6-b427be841121', NULL, 'docker', 'v2/team/app/manifests/sha256:61a8a1ce94d7630cee1c39b4990859695f51c408176a5b142915d85cf8f7c40f', 'docker-hosted@vol-652/chap-901/cc0d885f-ea06-4b2e-83c4-a8d0af59acdf', 'application/vnd.docker.distribution.manifest.v2+json', 439, NULL, NULL, '61a8a1ce94d7630cee1c39b4990859695f51c408176a5b142915d85cf8f7c40f', NULL, false, '2026-12-27 18:52:54.355322+00', '2026-12-27 18:52:53.499407+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 18:52:53.499407+00', '2026-12-27 18:52:53.499407+00'),
	('8ae7828e-7009-4c50-b354-5ecb164dfb29', 'b28c5722-dab7-441f-b4f6-b427be841121', NULL, 'docker', 'v2/team/app/manifests/1.0', 'docker-hosted@vol-652/chap-901/cc0d885f-ea06-4b2e-83c4-a8d0af59acdf', 'application/vnd.docker.distribution.manifest.v2+json', 439, NULL, NULL, '61a8a1ce94d7630cee1c39b4990859695f51c408176a5b142915d85cf8f7c40f', NULL, false, '2026-12-27 18:52:54.355322+00', '2026-12-27 18:52:53.499407+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 18:52:53.499407+00', '2026-12-27 18:52:53.499407+00'),
	('d89024b7-91a4-4499-b602-1382c77f519b', '299e6785-6d1f-4d91-a3f7-48b4af0732eb', '6ebbec46-4631-4fdb-af61-e242b04690e0', 'maven2', 'aopalliance/aopalliance/1.0/aopalliance-1.0.jar', 'team@vol-361/chap-393/b75b9c34-cacb-47e0-976e-aae24fc4afef', 'application/java-archive', 4467, '04177054e180d09e3998808efa0401c7', '0235ba8b489512805ac13a8f9ea77a1ca5ebe3e8', '0addec670fedcd3f113c5c8091d783280d23f75e3acb841b61a9cdb079376a08', '3f44a932d8c00cfeee2eb057bcd7c301a2d029063e0a916e1e20b3aec4877d19d67a2fd8aaf58fa2d5a00133d1602128a7f50912ffb6cabc7b0fdc7fbda3f8a1', false, '2026-12-27 18:52:54.35884+00', '2026-12-27 18:52:53.847582+00', 'proxy', NULL, '{}', '2026-12-27 18:52:53.847582+00', '2026-12-27 18:52:53.847582+00'),
	('0c5f3a3e-cab7-4708-8027-77fb93872877', 'c9bf8678-70e8-45cf-995e-2b011c2ade14', 'd33d0e68-2aea-4c1c-a271-53f9c2497507', 'maven2', 'aopalliance/aopalliance/1.0/aopalliance-1.0.pom', 'team@vol-361/chap-393/1bea3b1b-c53c-451e-a1d0-32ba266b943a', 'text/xml', 363, '9888dc04fe79d5afcf43e2697691fff9', '5128a2b0efbba460a1178d07773618e0986ea152', '26e82330157d6b844b67a8064945e206581e772977183e3e31fec6058aa9a59b', 'e15970e4dfe9a5df2d105a5f220f9950b0932e3e3d50534098e21ba2a602da375ecc17e5c0e54af8cf120da50c9148e749ed87e5153353b53bf92f8fced47425', false, '2026-12-27 18:52:54.360499+00', '2026-12-27 18:52:53.959736+00', 'proxy', NULL, '{}', '2026-12-27 18:52:53.959736+00', '2026-12-27 18:52:53.959736+00'),
	('806f44c6-b19f-43a6-b40e-689dd3dd7932', '22ed0e7b-51e5-45ef-96b8-2e62a54d8ad6', '66029be3-900c-41a8-9754-01567bca886f', 'maven2', 'aopalliance/aopalliance/1.0/aopalliance-1.0.jar', 'maven-central@vol-898/chap-622/239d7d44-7700-4c11-a200-8d6a1b5b863c', 'application/java-archive', 4467, '04177054e180d09e3998808efa0401c7', '0235ba8b489512805ac13a8f9ea77a1ca5ebe3e8', '0addec670fedcd3f113c5c8091d783280d23f75e3acb841b61a9cdb079376a08', '3f44a932d8c00cfeee2eb057bcd7c301a2d029063e0a916e1e20b3aec4877d19d67a2fd8aaf58fa2d5a00133d1602128a7f50912ffb6cabc7b0fdc7fbda3f8a1', false, '2026-12-27 18:52:54.357108+00', '2026-12-27 18:52:53.704862+00', 'proxy', NULL, '{}', '2026-12-27 18:52:53.704862+00', '2026-12-27 18:52:53.704862+00');


--
-- Data for Name: audit_log; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.audit_log VALUES
	(1, '2026-12-27 18:52:53.292505+00', 'deployer', 'UPLOAD', 'maven-releases', 'com/example/upgrade/library/1.0.0/library-1.0.0.jar', NULL, 266, '127.0.0.1', 'maven2', NULL),
	(2, '2026-12-27 18:52:53.301552+00', 'deployer', 'UPLOAD', 'maven-releases', 'com/example/upgrade/library/1.0.0/library-1.0.0.pom', NULL, 189, '127.0.0.1', 'maven2', NULL),
	(3, '2026-12-27 18:52:53.314851+00', 'deployer', 'UPLOAD', 'maven-snapshots', 'com/example/upgrade/library/1.1.0-SNAPSHOT/library-1.1.0-20260101.120000-1.jar', NULL, 275, '127.0.0.1', 'maven2', NULL),
	(4, '2026-12-27 18:52:53.323707+00', 'deployer', 'UPLOAD', 'maven-snapshots', 'com/example/upgrade/library/1.1.0-SNAPSHOT/library-1.1.0-20260101.120000-1.pom', NULL, 198, '127.0.0.1', 'maven2', NULL),
	(5, '2026-12-27 18:52:53.336894+00', 'deployer', 'UPLOAD', 'team-releases', 'com/example/upgrade/library/2.0.0/library-2.0.0.jar', NULL, 266, '127.0.0.1', 'maven2', NULL),
	(6, '2026-12-27 18:52:53.344482+00', 'deployer', 'UPLOAD', 'team-releases', 'com/example/upgrade/library/2.0.0/library-2.0.0.pom', NULL, 189, '127.0.0.1', 'maven2', NULL),
	(7, '2026-12-27 18:52:53.366386+00', 'deployer', 'UPLOAD', 'npm-hosted', 'upgrade-library', NULL, 742, '127.0.0.1', 'npm', NULL),
	(8, '2026-12-27 18:52:53.374491+00', 'deployer', 'DOWNLOAD', 'npm-hosted', 'upgrade-library', NULL, 623, '127.0.0.1', 'npm', 7),
	(9, '2026-12-27 18:52:53.385234+00', 'deployer', 'UPLOAD', 'npm-hosted', 'upgrade-library', NULL, 742, '127.0.0.1', 'npm', NULL),
	(10, '2026-12-27 18:52:53.390179+00', 'deployer', 'DOWNLOAD', 'npm-hosted', 'upgrade-library', NULL, 1018, '127.0.0.1', 'npm', 4),
	(11, '2026-12-27 18:52:53.39996+00', 'deployer', 'UPLOAD', 'npm-hosted', '@upgrade/scoped', NULL, 726, '127.0.0.1', 'npm', NULL),
	(12, '2026-12-27 18:52:53.404107+00', 'deployer', 'DOWNLOAD', 'npm-hosted', '@upgrade/scoped', NULL, 630, '127.0.0.1', 'npm', 3),
	(13, '2026-12-27 18:52:53.42168+00', 'deployer', 'UPLOAD', 'pypi-hosted', '', NULL, 910, '127.0.0.1', 'pypi', NULL),
	(14, '2026-12-27 18:52:53.447306+00', 'deployer', 'UPLOAD', 'nuget-hosted', 'api/v2/package', NULL, 677, '127.0.0.1', 'nuget', NULL),
	(15, '2026-12-27 18:52:53.454871+00', 'deployer', 'UPLOAD', 'team-files', 'docs/every-byte.bin', NULL, 256, '127.0.0.1', 'raw', NULL),
	(16, '2026-12-27 18:52:53.466731+00', 'deployer', 'UPLOAD', 'raw-hosted', 'hello.txt', NULL, 30, '127.0.0.1', 'raw', NULL),
	(17, '2026-12-27 18:52:53.483206+00', 'deployer', 'UPLOAD', 'docker-hosted', 'v2/team/app/blobs/uploads/80303c27-84d8-4132-b73f-150543bbb590', NULL, 86, '127.0.0.1', 'docker', NULL),
	(18, '2026-12-27 18:52:53.492462+00', 'deployer', 'UPLOAD', 'docker-hosted', 'v2/team/app/blobs/uploads/7481c682-0a7c-4e38-9c40-2f82f00e3ea1', NULL, 108, '127.0.0.1', 'docker', NULL),
	(19, '2026-12-27 18:52:53.501663+00', 'deployer', 'UPLOAD', 'docker-hosted', 'v2/team/app/manifests/1.0', NULL, 439, '127.0.0.1', 'docker', NULL),
	(20, '2026-12-27 18:52:53.706309+00', 'deployer', 'PROXY_FETCH', 'maven-central', 'aopalliance/aopalliance/1.0/aopalliance-1.0.jar', 'https://repo1.maven.org/maven2/aopalliance/aopalliance/1.0/aopalliance-1.0.jar', 4467, '127.0.0.1', 'maven2', 12),
	(21, '2026-12-27 18:52:53.708388+00', 'deployer', 'DOWNLOAD', 'maven-central', 'aopalliance/aopalliance/1.0/aopalliance-1.0.jar', NULL, 4467, '127.0.0.1', 'maven2', 206),
	(22, '2026-12-27 18:52:53.849137+00', 'deployer', 'PROXY_FETCH', 'partner', 'aopalliance/aopalliance/1.0/aopalliance-1.0.jar', 'https://repo1.maven.org/maven2/aopalliance/aopalliance/1.0/aopalliance-1.0.jar', 4467, '127.0.0.1', 'maven2', 11),
	(23, '2026-12-27 18:52:53.851131+00', 'deployer', 'DOWNLOAD', 'partner', 'aopalliance/aopalliance/1.0/aopalliance-1.0.jar', NULL, 4467, '127.0.0.1', 'maven2', 141),
	(24, '2026-12-27 18:52:53.96078+00', 'admin', 'PROXY_FETCH', 'guarded', 'aopalliance/aopalliance/1.0/aopalliance-1.0.pom', 'https://repo1.maven.org/maven2/aopalliance/aopalliance/1.0/aopalliance-1.0.pom', 363, '127.0.0.1', 'maven2', 6),
	(25, '2026-12-27 18:52:54.318129+00', 'admin', 'DOWNLOAD', 'maven-releases', 'com/example/upgrade/library/1.0.0/library-1.0.0.jar', NULL, 266, '127.0.0.1', 'maven2', 2),
	(26, '2026-12-27 18:52:54.319948+00', 'admin', 'DOWNLOAD', 'maven-releases', 'com/example/upgrade/library/1.0.0/library-1.0.0.pom', NULL, 189, '127.0.0.1', 'maven2', 1),
	(27, '2026-12-27 18:52:54.322063+00', 'admin', 'DOWNLOAD', 'maven-snapshots', 'com/example/upgrade/library/1.1.0-SNAPSHOT/library-1.1.0-20260101.120000-1.jar', NULL, 275, '127.0.0.1', 'maven2', 2),
	(28, '2026-12-27 18:52:54.323873+00', 'admin', 'DOWNLOAD', 'maven-snapshots', 'com/example/upgrade/library/1.1.0-SNAPSHOT/library-1.1.0-20260101.120000-1.pom', NULL, 198, '127.0.0.1', 'maven2', 1),
	(29, '2026-12-27 18:52:54.325444+00', 'admin', 'DOWNLOAD', 'team-releases', 'com/example/upgrade/library/2.0.0/library-2.0.0.jar', NULL, 266, '127.0.0.1', 'maven2', 1),
	(30, '2026-12-27 18:52:54.327064+00', 'admin', 'DOWNLOAD', 'team-releases', 'com/example/upgrade/library/2.0.0/library-2.0.0.pom', NULL, 189, '127.0.0.1', 'maven2', 1),
	(31, '2026-12-27 18:52:54.330072+00', 'admin', 'DOWNLOAD', 'team-maven', 'com/example/upgrade/library/2.0.0/library-2.0.0.jar', NULL, 266, '127.0.0.1', 'maven2', 3),
	(32, '2026-12-27 18:52:54.331998+00', 'admin', 'DOWNLOAD', 'npm-hosted', '-/upgrade-library-1.0.0.tgz', NULL, 206, '127.0.0.1', 'npm', 1),
	(33, '2026-12-27 18:52:54.333684+00', 'admin', 'DOWNLOAD', 'npm-hosted', '-/upgrade-library-1.1.0.tgz', NULL, 206, '127.0.0.1', 'npm', 1),
	(34, '2026-12-27 18:52:54.335129+00', 'admin', 'DOWNLOAD', 'npm-hosted', '@upgrade/scoped/-/scoped-1.0.0.tgz', NULL, 206, '127.0.0.1', 'npm', 1),
	(35, '2026-12-27 18:52:54.33732+00', 'admin', 'DOWNLOAD', 'pypi-hosted', 'packages/upgrade_library-1.0.0-py3-none-any.whl', NULL, 367, '127.0.0.1', 'pypi', 2),
	(36, '2026-12-27 18:52:54.339548+00', 'admin', 'DOWNLOAD', 'nuget-hosted', 'v3-flatcontainer/upgrade.library/1.0.0/upgrade.library.1.0.0.nupkg', NULL, 507, '127.0.0.1', 'nuget', 2),
	(37, '2026-12-27 18:52:54.341676+00', 'admin', 'DOWNLOAD', 'team-files', 'docs/every-byte.bin', NULL, 256, '127.0.0.1', 'raw', 1),
	(38, '2026-12-27 18:52:54.343794+00', 'admin', 'DOWNLOAD', 'raw-hosted', 'hello.txt', NULL, 30, '127.0.0.1', 'raw', 1),
	(39, '2026-12-27 18:52:54.347365+00', 'admin', 'DOWNLOAD', 'docker-hosted', 'v2/team/app/blobs/sha256:519bbf4427ce65cd05f107f39ad9b781e44ef756339f8343303f898f41e110d0', NULL, 86, '127.0.0.1', 'docker', 3),
	(40, '2026-12-27 18:52:54.353009+00', 'admin', 'DOWNLOAD', 'docker-hosted', 'v2/team/app/blobs/sha256:2cff7a4fc3d2632de21d82d1c42a71e2b54a35378893d627e0a197c789d338a6', NULL, 108, '127.0.0.1', 'docker', 5),
	(41, '2026-12-27 18:52:54.355596+00', 'admin', 'DOWNLOAD', 'docker-hosted', 'v2/team/app/manifests/1.0', NULL, 439, '127.0.0.1', 'docker', 2),
	(42, '2026-12-27 18:52:54.357509+00', 'admin', 'DOWNLOAD', 'maven-central', 'aopalliance/aopalliance/1.0/aopalliance-1.0.jar', NULL, 4467, '127.0.0.1', 'maven2', 1),
	(43, '2026-12-27 18:52:54.359197+00', 'admin', 'DOWNLOAD', 'partner', 'aopalliance/aopalliance/1.0/aopalliance-1.0.jar', NULL, 4467, '127.0.0.1', 'maven2', 1);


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
	('default', 'file', '{"path": "data/blobs/default"}', 'STARTED', '2026-12-27 18:52:49.774844+00', '2026-12-27 18:52:49.774844+00'),
	('maven-releases', 'File', '{"path": "data/blobs/maven-releases"}', 'STARTED', '2026-12-27 18:52:51.76991+00', '2026-12-27 18:52:51.76991+00'),
	('maven-snapshots', 'File', '{"path": "data/blobs/maven-snapshots"}', 'STARTED', '2026-12-27 18:52:51.781828+00', '2026-12-27 18:52:51.781828+00'),
	('maven-central', 'File', '{"path": "data/blobs/maven-central"}', 'STARTED', '2026-12-27 18:52:51.783832+00', '2026-12-27 18:52:51.783832+00'),
	('maven-public', 'File', '{"path": "data/blobs/maven-public"}', 'STARTED', '2026-12-27 18:52:51.78558+00', '2026-12-27 18:52:51.78558+00'),
	('npm-hosted', 'File', '{"path": "data/blobs/npm-hosted"}', 'STARTED', '2026-12-27 18:52:51.800819+00', '2026-12-27 18:52:51.800819+00'),
	('npm-proxy', 'File', '{"path": "data/blobs/npm-proxy"}', 'STARTED', '2026-12-27 18:52:51.802762+00', '2026-12-27 18:52:51.802762+00'),
	('npm-public', 'File', '{"path": "data/blobs/npm-public"}', 'STARTED', '2026-12-27 18:52:51.804562+00', '2026-12-27 18:52:51.804562+00'),
	('pypi-hosted', 'File', '{"path": "data/blobs/pypi-hosted"}', 'STARTED', '2026-12-27 18:52:51.809427+00', '2026-12-27 18:52:51.809427+00'),
	('pypi-proxy', 'File', '{"path": "data/blobs/pypi-proxy"}', 'STARTED', '2026-12-27 18:52:51.81116+00', '2026-12-27 18:52:51.81116+00'),
	('pypi-public', 'File', '{"path": "data/blobs/pypi-public"}', 'STARTED', '2026-12-27 18:52:51.812896+00', '2026-12-27 18:52:51.812896+00'),
	('nuget-hosted', 'File', '{"path": "data/blobs/nuget-hosted"}', 'STARTED', '2026-12-27 18:52:51.816713+00', '2026-12-27 18:52:51.816713+00'),
	('nuget-proxy', 'File', '{"path": "data/blobs/nuget-proxy"}', 'STARTED', '2026-12-27 18:52:51.818398+00', '2026-12-27 18:52:51.818398+00'),
	('nuget-public', 'File', '{"path": "data/blobs/nuget-public"}', 'STARTED', '2026-12-27 18:52:51.819938+00', '2026-12-27 18:52:51.819938+00'),
	('raw-hosted', 'File', '{"path": "data/blobs/raw-hosted"}', 'STARTED', '2026-12-27 18:52:51.823567+00', '2026-12-27 18:52:51.823567+00'),
	('docker-hosted', 'File', '{"path": "data/blobs/docker-hosted"}', 'STARTED', '2026-12-27 18:52:51.825403+00', '2026-12-27 18:52:51.825403+00'),
	('docker-hub-proxy', 'File', '{"path": "data/blobs/docker-hub-proxy"}', 'STARTED', '2026-12-27 18:52:51.827054+00', '2026-12-27 18:52:51.827054+00'),
	('docker-public', 'File', '{"path": "data/blobs/docker-public"}', 'STARTED', '2026-12-27 18:52:51.828621+00', '2026-12-27 18:52:51.828621+00'),
	('team', 'File', '{"path": "data/blobs/team"}', 'STARTED', '2026-12-27 18:52:53.168754+00', '2026-12-27 18:52:53.168754+00');


--
-- Data for Name: cleanup_policies; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.cleanup_policies VALUES
	('old-snapshots', 'maven2', 'Upgrade test', '{"lastDownloadedDays": 30}', '2026-12-27 18:52:53.99558+00'),
	('unused-files', 'raw', 'Upgrade test', '{"lastDownloaded": 365}', '2026-12-27 18:52:54.029507+00');


--
-- Data for Name: components; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.components VALUES
	('f6ece033-4e41-42fe-a8cc-789a463e81d6', '1891274b-9579-487d-9e23-64552219296b', 'maven2', 'com.example.upgrade', 'library', '1.0.0', '{}', '2026-12-27 18:52:53.288358+00', '2026-12-27 18:52:53.288358+00'),
	('d0bc60bb-7a30-4419-93e3-d97f6730a8ba', 'ccc27aea-ca6e-47d8-b66d-708097846169', 'maven2', 'com.example.upgrade', 'library', '1.1.0-SNAPSHOT', '{}', '2026-12-27 18:52:53.313794+00', '2026-12-27 18:52:53.313794+00'),
	('27c43635-7ff3-40ea-bbf8-91ee491a85f0', '5c7e92cc-5de7-4433-9f97-557431b1ce70', 'maven2', 'com.example.upgrade', 'library', '2.0.0', '{}', '2026-12-27 18:52:53.335789+00', '2026-12-27 18:52:53.335789+00'),
	('2620f2a9-8153-4f26-ba79-ad03361a7c9b', '621f1eab-495d-458d-bb97-68218642b9f1', 'npm', NULL, 'upgrade-library', '1.0.0', '{"manifest": {"main": "index.js", "name": "upgrade-library", "version": "1.0.0"}}', '2026-12-27 18:52:53.363792+00', '2026-12-27 18:52:53.363792+00'),
	('3a23c290-3168-4afc-80bf-29848a98c0d5', '621f1eab-495d-458d-bb97-68218642b9f1', 'npm', NULL, 'upgrade-library', '1.1.0', '{"manifest": {"main": "index.js", "name": "upgrade-library", "version": "1.1.0"}}', '2026-12-27 18:52:53.383706+00', '2026-12-27 18:52:53.383706+00'),
	('3bf07b8c-bb75-41fc-b9f6-4ad9ba72b663', '621f1eab-495d-458d-bb97-68218642b9f1', 'npm', '@upgrade', 'scoped', '1.0.0', '{"manifest": {"main": "index.js", "name": "@upgrade/scoped", "version": "1.0.0"}}', '2026-12-27 18:52:53.398363+00', '2026-12-27 18:52:53.398363+00'),
	('bd706dcc-12d9-4242-bb60-cb7d4858d6d3', '9f2713cc-0c13-43c0-8fbb-c83a51e9a152', 'pypi', NULL, 'upgrade-library', '1.0.0', '{}', '2026-12-27 18:52:53.420735+00', '2026-12-27 18:52:53.420735+00'),
	('47a1431f-b197-4d0b-bce2-73b69b6a0e64', '36038109-de16-45bc-be65-832537fe7f3b', 'nuget', NULL, 'upgrade.library', '1.0.0', '{"authors": "upgrade-test", "originalId": "Upgrade.Library", "description": "Upgrade test", "dependencies": "[]", "originalVersion": "1.0.0"}', '2026-12-27 18:52:53.444916+00', '2026-12-27 18:52:53.444916+00'),
	('60852ecf-02ff-4ddd-ade3-71ec0b83e379', '2f1eb830-c79c-4245-84ea-0f52e57ec334', 'raw', 'docs', 'every-byte.bin', '1', '{}', '2026-12-27 18:52:53.454139+00', '2026-12-27 18:52:53.454139+00'),
	('66ae19f4-27b7-4eab-83b1-1d4110f66b6f', 'b05baf91-e66d-464f-8b83-81852157d2b5', 'raw', NULL, 'hello.txt', '1', '{}', '2026-12-27 18:52:53.465901+00', '2026-12-27 18:52:53.465901+00'),
	('a8fe6a65-5b25-4f2b-9bc4-f3007127d524', 'b28c5722-dab7-441f-b4f6-b427be841121', 'docker', 'team', 'app', '1.0', '{}', '2026-12-27 18:52:53.499407+00', '2026-12-27 18:52:53.499407+00'),
	('66029be3-900c-41a8-9754-01567bca886f', '22ed0e7b-51e5-45ef-96b8-2e62a54d8ad6', 'maven2', 'aopalliance', 'aopalliance', '1.0', '{}', '2026-12-27 18:52:53.704862+00', '2026-12-27 18:52:53.704862+00'),
	('6ebbec46-4631-4fdb-af61-e242b04690e0', '299e6785-6d1f-4d91-a3f7-48b4af0732eb', 'maven2', 'aopalliance', 'aopalliance', '1.0', '{}', '2026-12-27 18:52:53.847582+00', '2026-12-27 18:52:53.847582+00'),
	('d33d0e68-2aea-4c1c-a271-53f9c2497507', 'c9bf8678-70e8-45cf-995e-2b011c2ade14', 'maven2', 'aopalliance', 'aopalliance', '1.0', '{}', '2026-12-27 18:52:53.959736+00', '2026-12-27 18:52:53.959736+00');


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
	('pkg:maven/aopalliance/aopalliance@1.0', 'maven', 'UNKNOWN', NULL, '{}', NULL, NULL, NULL, 0, NULL, '2026-12-27 18:52:53.968757+00', '2026-12-27 18:52:53.968757+00');


--
-- Data for Name: firewall_enforcement_settings; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.firewall_enforcement_settings VALUES
	(1, true, true, '2026-12-27 18:52:53.911371+00', '2026-12-27 18:52:53.911371+00', 'admin');


--
-- Data for Name: firewall_exemption; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: firewall_policy; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.firewall_policy VALUES
	('87ce25e3-69ff-466b-801c-0b8ceafa294b', 'Default', 'Blocks components with a critical advisory (CVSS >= 9.0) and components flagged as malicious. Applies to repositories in QUARANTINE mode while firewall enforcement is switched on.', true, '2026-12-27 18:52:49.833514+00', 'system'),
	('545508e2-a328-406d-a523-65cc80945991', 'Nothing unknown', 'Upgrade test', false, '2026-12-27 18:52:53.874401+00', 'admin');


--
-- Data for Name: firewall_policy_rule; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.firewall_policy_rule VALUES
	('050fd0ff-608a-4a6d-bc7d-04d5e56dbf70', '87ce25e3-69ff-466b-801c-0b8ceafa294b', 'CVSS_THRESHOLD', 'BLOCK', '{"minScore": 9.0}', true),
	('d0616326-1665-457c-a263-8e583e6cd9db', '87ce25e3-69ff-466b-801c-0b8ceafa294b', 'KNOWN_MALICIOUS', 'BLOCK', '{}', true),
	('ca98b4e1-fdce-40cc-ba3a-afa344b445c5', '545508e2-a328-406d-a523-65cc80945991', 'UNKNOWN_COMPONENT', 'BLOCK', '{}', true),
	('54e848c1-245e-461e-bdd8-c6e8ff5f79f4', '545508e2-a328-406d-a523-65cc80945991', 'CVSS_THRESHOLD', 'WARN', '{"minScore": 7.5}', false);


--
-- Data for Name: firewall_quarantine; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.firewall_quarantine VALUES
	('a88fbda9-f710-4baf-bc92-0de36f631919', 'c9bf8678-70e8-45cf-995e-2b011c2ade14', 'guarded', 'pkg:maven/aopalliance/aopalliance@1.0', NULL, 'aopalliance/aopalliance/1.0/aopalliance-1.0.pom', NULL, 'QUARANTINED', 'UNKNOWN_COMPONENT', NULL, '545508e2-a328-406d-a523-65cc80945991', '{"path": "aopalliance/aopalliance/1.0/aopalliance-1.0.pom", "rules": [{"action": "BLOCK", "reason": "no advisory source has any entry for pkg:maven/aopalliance/aopalliance@1.0", "ruleType": "UNKNOWN_COMPONENT"}], "outcome": "CLEAN", "request": {"user": "admin", "method": "GET", "clientIp": "127.0.0.1"}, "policyName": "Nothing unknown", "componentKey": "pkg:maven/aopalliance/aopalliance@1.0", "decisionReason": "QUARANTINED"}', '2026-12-27 18:52:53.9743+00', '2026-12-27 18:52:54.362547+00', 2, NULL, '2026-12-27 18:52:53.9743+00', NULL, NULL, NULL, NULL, '2026-12-27 18:52:53.9743+00', '2026-12-27 18:52:53.9743+00');


--
-- Data for Name: firewall_repository_config; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.firewall_repository_config VALUES
	('c9bf8678-70e8-45cf-995e-2b011c2ade14', 'QUARANTINE', '545508e2-a328-406d-a523-65cc80945991', 'FAIL_CLOSED', '2026-12-27 18:52:53.895594+00', '2026-12-27 18:52:53.906209+00');


--
-- Data for Name: firewall_violation; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.firewall_violation VALUES
	(1, 'c9bf8678-70e8-45cf-995e-2b011c2ade14', 'guarded', 'pkg:maven/aopalliance/aopalliance@1.0', '545508e2-a328-406d-a523-65cc80945991', 'UNKNOWN_COMPONENT', 'BLOCK', '{}', '2026-12-27 18:52:53.977472+00', '{"ip": "127.0.0.1", "mode": "QUARANTINE", "path": "aopalliance/aopalliance/1.0/aopalliance-1.0.pom", "rule": "UNKNOWN_COMPONENT", "user": "admin", "phase": "enforcement", "method": "GET", "policy": "Nothing unknown", "blocked": true, "sources": [], "decision": "QUARANTINED", "enforced": true, "exempted": false, "failMode": "FAIL_CLOSED", "findings": [], "undecided": false, "confidence": null, "modeSource": "repository-config", "ruleAction": "BLOCK", "ruleReason": "no advisory source has any entry for pkg:maven/aopalliance/aopalliance@1.0", "preExisting": false, "quarantined": true, "findingCount": 0, "quarantineId": "a88fbda9-f710-4baf-bc92-0de36f631919", "failModeApplied": false, "assignedPolicyId": "545508e2-a328-406d-a523-65cc80945991", "nextEvaluationAt": "2026-12-27T18:52:53.974300Z", "quarantineReason": "UNKNOWN_COMPONENT", "enforcementDeferred": false}');


--
-- Data for Name: flyway_schema_history; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.flyway_schema_history VALUES
	(1, '1', 'initial schema', 'SQL', 'V1__initial_schema.sql', -408607876, 'megarepo', '2026-12-27 19:52:49.742394', 20, true),
	(2, '2', 'seed default data', 'SQL', 'V2__seed_default_data.sql', 1848789643, 'megarepo', '2026-12-27 19:52:49.77249', 2, true),
	(3, '3', 'fix admin password', 'SQL', 'V3__fix_admin_password.sql', 205642938, 'megarepo', '2026-12-27 19:52:49.778382', 0, true),
	(4, '4', 'audit log', 'SQL', 'V4__audit_log.sql', 2060672486, 'megarepo', '2026-12-27 19:52:49.781197', 2, true),
	(5, '5', 'ldap servers', 'SQL', 'V5__ldap_servers.sql', -1898986587, 'megarepo', '2026-12-27 19:52:49.785728', 2, true),
	(6, '6', 'ssl certificates', 'SQL', 'V6__ssl_certificates.sql', 1908406901, 'megarepo', '2026-12-27 19:52:49.790348', 1, true),
	(7, '7', 'add nx viewer role', 'SQL', 'V7__add_nx_viewer_role.sql', -292269773, 'megarepo', '2026-12-27 19:52:49.793659', 1, true),
	(8, '8', 'nvd firewall', 'SQL', 'V8__nvd_firewall.sql', 1546130384, 'megarepo', '2026-12-27 19:52:49.796149', 7, true),
	(9, '9', 'fix maven format string', 'SQL', 'V9__fix_maven_format_string.sql', 1148310618, 'megarepo', '2026-12-27 19:52:49.80584', 2, true),
	(10, '10', 'outbound proxy settings', 'SQL', 'V10__outbound_proxy_settings.sql', 1126607902, 'megarepo', '2026-12-27 19:52:49.809648', 1, true),
	(11, '11', 'firewall policies', 'SQL', 'V11__firewall_policies.sql', -180926744, 'megarepo', '2026-12-27 19:52:49.812918', 3, true),
	(12, '12', 'firewall advisories', 'SQL', 'V12__firewall_advisories.sql', -801022850, 'megarepo', '2026-12-27 19:52:49.818541', 3, true),
	(13, '13', 'firewall violations', 'SQL', 'V13__firewall_violations.sql', 906803202, 'megarepo', '2026-12-27 19:52:49.823718', 2, true),
	(14, '14', 'advisory affected name index', 'SQL', 'V14__advisory_affected_name_index.sql', 1891181663, 'megarepo', '2026-12-27 19:52:49.828088', 0, true),
	(15, '15', 'advisory sync task', 'SQL', 'V15__advisory_sync_task.sql', 1468125406, 'megarepo', '2026-12-27 19:52:49.830329', 0, true),
	(16, '16', 'firewall enforcement', 'SQL', 'V16__firewall_enforcement.sql', 2113978701, 'megarepo', '2026-12-27 19:52:49.832336', 2, true),
	(17, '17', 'firewall quarantine exemptions', 'SQL', 'V17__firewall_quarantine_exemptions.sql', -447660537, 'megarepo', '2026-12-27 19:52:49.836242', 5, true),
	(18, '18', 'firewall migrate nvd whitelist', 'SQL', 'V18__firewall_migrate_nvd_whitelist.sql', -478895288, 'megarepo', '2026-12-27 19:52:49.844802', 1, true),
	(19, '19', 'firewall phase2 tasks', 'SQL', 'V19__firewall_phase2_tasks.sql', -1291781987, 'megarepo', '2026-12-27 19:52:49.847601', 0, true),
	(20, '20', 'instance secrets', 'SQL', 'V20__instance_secrets.sql', 101653990, 'megarepo', '2026-12-27 19:52:49.849852', 0, true),
	(21, '21', 'retire published passwords', 'SQL', 'V21__retire_published_passwords.sql', -1944279160, 'megarepo', '2026-12-27 19:52:49.852263', 0, true),
	(22, '22', 'unique component coordinates', 'SQL', 'V22__unique_component_coordinates.sql', 1454173432, 'megarepo', '2026-12-27 19:52:49.854655', 3, true),
	(23, '23', 'npm dist tags and write policy', 'SQL', 'V23__npm_dist_tags_and_write_policy.sql', 1036215158, 'megarepo', '2026-12-27 19:52:49.859912', 1, true),
	(24, '24', 'background tasks audit retention user status', 'SQL', 'V24__background_tasks_audit_retention_user_status.sql', 373367228, 'megarepo', '2026-12-27 19:52:49.863509', 1, true),
	(25, '25', 'repository permissions', 'SQL', 'V25__repository_permissions.sql', -1210369622, 'megarepo', '2026-12-27 19:52:49.86726', 1, true),
	(26, '26', 'company network', 'SQL', 'V26__company_network.sql', 718409969, 'megarepo', '2026-12-27 19:52:49.870797', 3, true),
	(27, '27', 'deferred blob deletion', 'SQL', 'V27__deferred_blob_deletion.sql', -1662768568, 'megarepo', '2026-12-27 19:52:49.876483', 3, true);


--
-- Data for Name: group_members; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.group_members VALUES
	('ad575cd5-a248-49b2-8b5c-c04b9c53bb09', '1891274b-9579-487d-9e23-64552219296b', 0),
	('ad575cd5-a248-49b2-8b5c-c04b9c53bb09', 'ccc27aea-ca6e-47d8-b66d-708097846169', 1),
	('ad575cd5-a248-49b2-8b5c-c04b9c53bb09', '22ed0e7b-51e5-45ef-96b8-2e62a54d8ad6', 2),
	('cc2225f7-730a-4991-ab73-ffb0939a183d', '621f1eab-495d-458d-bb97-68218642b9f1', 0),
	('cc2225f7-730a-4991-ab73-ffb0939a183d', '6e481039-a78d-49f3-b0f7-5efb5943ce06', 1),
	('6573b964-9a27-44fa-baa8-3a351a85c79f', '9f2713cc-0c13-43c0-8fbb-c83a51e9a152', 0),
	('6573b964-9a27-44fa-baa8-3a351a85c79f', '3985094e-3d00-40cd-a354-e9a3056ac4fe', 1),
	('1c1434a2-ef70-45e6-b0ac-8b889990379f', '36038109-de16-45bc-be65-832537fe7f3b', 0),
	('1c1434a2-ef70-45e6-b0ac-8b889990379f', '6cbbf991-38a5-47a2-99b5-4931ca28937d', 1),
	('530233d6-3136-461f-8935-fb9635cff287', 'b28c5722-dab7-441f-b4f6-b427be841121', 0),
	('530233d6-3136-461f-8935-fb9635cff287', '86ef6b39-17b0-4f08-81bd-533915804e28', 1),
	('46393bea-b041-4da0-9b7c-c57c2d68a5d2', '5c7e92cc-5de7-4433-9f97-557431b1ce70', 0),
	('46393bea-b041-4da0-9b7c-c57c2d68a5d2', '22ed0e7b-51e5-45ef-96b8-2e62a54d8ad6', 1);


--
-- Data for Name: instance_secrets; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.instance_secrets VALUES
	('jwt-signing-secret', 'VD-36OBPcuPt2PBwCIzS7J13_r9PDT95216cuLhVo55x_jMKo5-yc2KpvUZfc0yo', '2026-12-27 18:52:50.791126+00'),
	('initial-admin-password-hash', '$2a$10$Mmgb4VUWKOYeXb1z0Xtr3ubNPxZxsUv5hWPjZJef6fLlEgRZjasge', '2026-12-27 18:52:51.627587+00');


--
-- Data for Name: known_logins; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.known_logins VALUES
	('admin', '127.0.0.1', '2026-12-27 18:52:52.783983+00'),
	('deployer', '127.0.0.1', '2026-12-27 18:52:53.265788+00');


--
-- Data for Name: ldap_servers; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.ldap_servers VALUES
	('2e24ff50-761e-4d44-bf22-4fa9b0196481', 'directory', 1, 'ldaps', 'ldap.example.com', 636, 'dc=example,dc=com', 'SIMPLE', 'cn=upgrade-test', 'upgrade-test-ldap', 5, 0, 0, 'ou=people', true, 'inetOrgPerson', 'uid', 'cn', 'mail', false, 'STATIC', NULL, false, NULL, NULL, NULL, NULL, NULL, false, '2026-12-27 18:52:54.014242+00', '2026-12-27 18:52:54.014242+00');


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
	('621f1eab-495d-458d-bb97-68218642b9f1', 'upgrade-library', 'latest', '3a23c290-3168-4afc-80bf-29848a98c0d5', '2026-12-27 18:52:53.383706+00'),
	('621f1eab-495d-458d-bb97-68218642b9f1', '@upgrade/scoped', 'latest', '3bf07b8c-bb75-41fc-b9f6-4ad9ba72b663', '2026-12-27 18:52:53.398363+00');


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
	('nx-all', 'wildcard', 'All permissions', true, '{"pattern": "nexus:*"}', '2026-12-27 18:52:49.774844+00'),
	('nx-repository-view-*-*-*', 'repository-view', 'All repository view permissions', true, '{"format": "*", "actions": "*", "repository": "*"}', '2026-12-27 18:52:49.774844+00'),
	('nx-repository-admin-*-*-*', 'repository-admin', 'All repository admin permissions', true, '{"format": "*", "actions": "*", "repository": "*"}', '2026-12-27 18:52:49.774844+00'),
	('nx-blobstores-all', 'application', 'All blob store permissions', true, '{"domain": "blobstores", "actions": "*"}', '2026-12-27 18:52:49.774844+00'),
	('nx-users-all', 'application', 'All user permissions', true, '{"domain": "users", "actions": "*"}', '2026-12-27 18:52:49.774844+00'),
	('nx-roles-all', 'application', 'All role permissions', true, '{"domain": "roles", "actions": "*"}', '2026-12-27 18:52:49.774844+00'),
	('nx-repository-view-*-*-browse', 'repository-view', 'Browse all repositories', true, '{"format": "*", "actions": "browse", "repository": "*"}', '2026-12-27 18:52:49.774844+00'),
	('nx-repository-view-*-*-read', 'repository-view', 'Read all repositories', true, '{"format": "*", "actions": "read", "repository": "*"}', '2026-12-27 18:52:49.774844+00');


--
-- Data for Name: repositories; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.repositories VALUES
	('1891274b-9579-487d-9e23-64552219296b', 'maven-releases', 'maven2', 'HOSTED', true, 'maven-releases', '{"storage": {"writePolicy": "ALLOW_ONCE"}}', '2026-12-27 18:52:51.77934+00', '2026-12-27 18:52:51.77934+00'),
	('ccc27aea-ca6e-47d8-b66d-708097846169', 'maven-snapshots', 'maven2', 'HOSTED', true, 'maven-snapshots', '{"storage": {"writePolicy": "ALLOW"}}', '2026-12-27 18:52:51.782804+00', '2026-12-27 18:52:51.782804+00'),
	('22ed0e7b-51e5-45ef-96b8-2e62a54d8ad6', 'maven-central', 'maven2', 'PROXY', true, 'maven-central', '{"proxy": {"remoteUrl": "https://repo1.maven.org/maven2/"}}', '2026-12-27 18:52:51.784665+00', '2026-12-27 18:52:51.784665+00'),
	('ad575cd5-a248-49b2-8b5c-c04b9c53bb09', 'maven-public', 'maven2', 'GROUP', true, 'maven-public', '{"group": {"memberNames": ["maven-releases", "maven-snapshots", "maven-central"]}}', '2026-12-27 18:52:51.786394+00', '2026-12-27 18:52:51.786394+00'),
	('621f1eab-495d-458d-bb97-68218642b9f1', 'npm-hosted', 'npm', 'HOSTED', true, 'npm-hosted', '{"storage": {"writePolicy": "ALLOW_ONCE"}}', '2026-12-27 18:52:51.801789+00', '2026-12-27 18:52:51.801789+00'),
	('6e481039-a78d-49f3-b0f7-5efb5943ce06', 'npm-proxy', 'npm', 'PROXY', true, 'npm-proxy', '{"proxy": {"remoteUrl": "https://registry.npmjs.org/"}}', '2026-12-27 18:52:51.803619+00', '2026-12-27 18:52:51.803619+00'),
	('cc2225f7-730a-4991-ab73-ffb0939a183d', 'npm-public', 'npm', 'GROUP', true, 'npm-public', '{"group": {"memberNames": ["npm-hosted", "npm-proxy"]}}', '2026-12-27 18:52:51.805479+00', '2026-12-27 18:52:51.805479+00'),
	('9f2713cc-0c13-43c0-8fbb-c83a51e9a152', 'pypi-hosted', 'pypi', 'HOSTED', true, 'pypi-hosted', '{"storage": {"writePolicy": "ALLOW_ONCE"}}', '2026-12-27 18:52:51.81032+00', '2026-12-27 18:52:51.81032+00'),
	('3985094e-3d00-40cd-a354-e9a3056ac4fe', 'pypi-proxy', 'pypi', 'PROXY', true, 'pypi-proxy', '{"proxy": {"remoteUrl": "https://pypi.org/simple/"}}', '2026-12-27 18:52:51.812009+00', '2026-12-27 18:52:51.812009+00'),
	('6573b964-9a27-44fa-baa8-3a351a85c79f', 'pypi-public', 'pypi', 'GROUP', true, 'pypi-public', '{"group": {"memberNames": ["pypi-hosted", "pypi-proxy"]}}', '2026-12-27 18:52:51.813737+00', '2026-12-27 18:52:51.813737+00'),
	('36038109-de16-45bc-be65-832537fe7f3b', 'nuget-hosted', 'nuget', 'HOSTED', true, 'nuget-hosted', '{"storage": {"writePolicy": "ALLOW_ONCE"}}', '2026-12-27 18:52:51.817589+00', '2026-12-27 18:52:51.817589+00'),
	('6cbbf991-38a5-47a2-99b5-4931ca28937d', 'nuget-proxy', 'nuget', 'PROXY', true, 'nuget-proxy', '{"proxy": {"remoteUrl": "https://api.nuget.org/v3/index.json"}}', '2026-12-27 18:52:51.819146+00', '2026-12-27 18:52:51.819146+00'),
	('1c1434a2-ef70-45e6-b0ac-8b889990379f', 'nuget-public', 'nuget', 'GROUP', true, 'nuget-public', '{"group": {"memberNames": ["nuget-hosted", "nuget-proxy"]}}', '2026-12-27 18:52:51.820734+00', '2026-12-27 18:52:51.820734+00'),
	('b05baf91-e66d-464f-8b83-81852157d2b5', 'raw-hosted', 'raw', 'HOSTED', true, 'raw-hosted', '{"storage": {"writePolicy": "ALLOW"}}', '2026-12-27 18:52:51.824344+00', '2026-12-27 18:52:51.824344+00'),
	('b28c5722-dab7-441f-b4f6-b427be841121', 'docker-hosted', 'docker', 'HOSTED', true, 'docker-hosted', '{"storage": {"writePolicy": "ALLOW"}}', '2026-12-27 18:52:51.826229+00', '2026-12-27 18:52:51.826229+00'),
	('86ef6b39-17b0-4f08-81bd-533915804e28', 'docker-hub-proxy', 'docker', 'PROXY', true, 'docker-hub-proxy', '{"proxy": {"remoteUrl": "https://registry-1.docker.io/"}}', '2026-12-27 18:52:51.827841+00', '2026-12-27 18:52:51.827841+00'),
	('530233d6-3136-461f-8935-fb9635cff287', 'docker-public', 'docker', 'GROUP', true, 'docker-public', '{"group": {"memberNames": ["docker-hosted", "docker-hub-proxy"]}}', '2026-12-27 18:52:51.829414+00', '2026-12-27 18:52:51.829414+00'),
	('2f1eb830-c79c-4245-84ea-0f52e57ec334', 'team-files', 'raw', 'HOSTED', true, 'team', '{"storage": {"writePolicy": "ALLOW"}}', '2026-12-27 18:52:53.182303+00', '2026-12-27 18:52:53.182303+00'),
	('5c7e92cc-5de7-4433-9f97-557431b1ce70', 'team-releases', 'maven2', 'HOSTED', true, 'team', '{"storage": {"writePolicy": "ALLOW_ONCE"}}', '2026-12-27 18:52:53.189454+00', '2026-12-27 18:52:53.189454+00'),
	('c9bf8678-70e8-45cf-995e-2b011c2ade14', 'guarded', 'maven2', 'PROXY', true, 'team', '{"proxy": {"remoteUrl": "https://repo1.maven.org/maven2/"}}', '2026-12-27 18:52:53.201392+00', '2026-12-27 18:52:53.201392+00'),
	('46393bea-b041-4da0-9b7c-c57c2d68a5d2', 'team-maven', 'maven2', 'GROUP', true, 'team', '{"group": {"memberNames": ["team-releases", "maven-central"]}}', '2026-12-27 18:52:53.205714+00', '2026-12-27 18:52:53.205714+00'),
	('299e6785-6d1f-4d91-a3f7-48b4af0732eb', 'partner', 'maven2', 'PROXY', true, 'team', '{"proxy": {"password": "upgrade-test-upstream", "username": "upgrade-test", "remoteUrl": "https://repo1.maven.org/maven2/", "routingRule": "no-internal"}}', '2026-12-27 18:52:53.1972+00', '2026-12-27 18:52:54.042275+00');


--
-- Data for Name: repository_cleanup_policies; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.repository_cleanup_policies VALUES
	('2f1eb830-c79c-4245-84ea-0f52e57ec334', 'unused-files');


--
-- Data for Name: repository_permission_settings; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.repository_permission_settings VALUES
	(1, true, '2026-12-27 18:52:54.03368+00', 'admin');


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
	('nx-admin', 'nx-admin', 'Administrator Role', 'default', true, '2026-12-27 18:52:49.774844+00', '2026-12-27 18:52:49.774844+00'),
	('nx-anonymous', 'nx-anonymous', 'Anonymous Role', 'default', true, '2026-12-27 18:52:49.774844+00', '2026-12-27 18:52:49.774844+00'),
	('nx-viewer', 'nx-viewer', 'Read-only viewer role (default for LDAP users)', 'default', true, '2026-12-27 18:52:49.7945+00', '2026-12-27 18:52:49.7945+00'),
	('nx-publisher', 'nx-publisher', 'Read, publish and replace artifacts in all repositories, for example for CI', 'default', true, '2026-12-27 18:52:49.868357+00', '2026-12-27 18:52:49.868357+00'),
	('nx-repository-manager', 'nx-repository-manager', 'Create, change and delete repositories, and read them', 'default', true, '2026-12-27 18:52:49.868357+00', '2026-12-27 18:52:49.868357+00'),
	('team-deployer', 'Team deployer', 'May publish', 'default', false, '2026-12-27 18:52:53.022232+00', '2026-12-27 18:52:53.022232+00');


--
-- Data for Name: routing_rules; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.routing_rules VALUES
	('no-internal', 'Upgrade test', 'BLOCK', '{"patterns": ["^/com/example/.*"]}', '2026-12-27 18:52:54.002182+00');


--
-- Data for Name: scheduled_tasks; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.scheduled_tasks VALUES
	('15ebbaa3-8bdf-400d-843f-429cd1401696', 'Advisory sync (repository firewall)', 'security.advisory.sync', '0 30 2 * * ?', '{}', true, 'WAITING', NULL, NULL, '2026-12-27 19:52:49.831038+00', NULL, '2026-12-27 18:52:49.831038+00', NULL, NULL),
	('94573bd8-04ce-468a-ba5d-b8a2519fcf16', 'Firewall quarantine re-evaluation', 'security.firewall.quarantine.reevaluate', '0 */15 * * * ?', '{}', true, 'WAITING', NULL, NULL, '2026-12-27 19:07:49.848485+00', NULL, '2026-12-27 18:52:49.848485+00', NULL, NULL),
	('9ba5e390-ffac-4aa1-9ae1-74c07a94b2bf', 'Firewall exemption expiry', 'security.firewall.exemption.expiry', '0 0 6 * * ?', '{}', true, 'WAITING', NULL, NULL, '2026-12-27 20:52:49.848485+00', NULL, '2026-12-27 18:52:49.848485+00', NULL, NULL),
	('fb351193-76bb-454a-b88d-3125518277e8', 'Firewall component facts resolution', 'security.firewall.facts.resolve', '0 3/10 * * * ?', '{}', true, 'WAITING', NULL, NULL, '2026-12-27 19:12:49.848485+00', NULL, '2026-12-27 18:52:49.848485+00', NULL, NULL),
	('ed95398b-1759-4e89-9434-e75725e3de72', 'Purge old audit log entries', 'audit.purge', '0 0 4 * * ?', '{}', true, 'WAITING', NULL, NULL, '2026-12-28 18:52:49.86465+00', NULL, '2026-12-27 18:52:49.86465+00', NULL, NULL),
	('c87e9ed0-667c-42e8-9bb4-feb7a805b706', 'Check blob stores', 'blobstore.check', '0 0 5 ? * SUN', '{}', true, 'WAITING', NULL, NULL, '2026-12-27 19:52:49.877531+00', NULL, '2026-12-27 18:52:49.877531+00', NULL, NULL),
	('d14ccee6-d94e-4a5c-b16f-35213eb5d112', 'Cleanup repositories', 'repository.cleanup', '0 0 1 * * ?', '{}', true, 'WAITING', NULL, NULL, '2026-12-28 01:00:00+00', NULL, '2026-12-27 18:52:49.774844+00', NULL, NULL),
	('1b0e73df-5643-41fb-af58-1805052d7f12', 'Compact blob store', 'blobstore.compact', '0 0 2 * * ?', '{"blobStoreName": "default"}', true, 'WAITING', NULL, NULL, '2026-12-28 02:00:00+00', NULL, '2026-12-27 18:52:49.774844+00', NULL, NULL),
	('4b3573da-7242-4ada-aef9-8dd2bf3a1343', 'Purge negative cache', 'proxy.negative-cache.purge', '0 */15 * * * ?', '{}', true, 'WAITING', NULL, NULL, '2026-12-27 19:00:00+00', NULL, '2026-12-27 18:52:49.774844+00', NULL, NULL),
	('153d01c1-36ec-4f18-bee3-80f24aabc133', 'NVD firewall sync', 'security.nvd.sync', '0 0 3 * * ?', '{}', true, 'WAITING', NULL, NULL, '2026-12-28 03:00:00+00', NULL, '2026-12-27 18:52:49.797655+00', NULL, NULL);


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
	('anonymous', 'Anonymous', 'User', 'anonymous@example.com', '!no-password', 'ACTIVE', 'default', '2026-12-27 18:52:49.774844+00', '2026-12-27 18:52:49.853092+00', NULL),
	('admin', 'Administrator', '', 'admin@example.com', '$2a$10$GX4Sav513vLFFBHKNUAEUOkdyUNsQU.7ZrWrL0h651rO9R81C6Dua', 'ACTIVE', 'default', '2026-12-27 18:52:49.774844+00', '2026-12-27 18:52:52.944139+00', '0d199477-412c-4557-b603-43ab4b1de7ea'),
	('deployer', 'Upgrade', 'Test', 'deployer@example.com', '$2a$10$vf9JOkpHkUiABlfASwXePuHwIyu0WeRs9gamNQJsIHXOTS/kD.dMG', 'ACTIVE', 'default', '2026-12-27 18:52:53.093941+00', '2026-12-27 18:52:53.093941+00', '1ccd621f-643c-4068-8338-7d42dfa940e3'),
	('former-colleague', 'Upgrade', 'Test', 'former-colleague@example.com', '$2a$10$m8DgAZejo.XDPl6RCGPnqu/mSYd7X/oVt7adquQNTpuqcdYniqv8q', 'DISABLED', 'default', '2026-12-27 18:52:53.154401+00', '2026-12-27 18:52:53.161171+00', '84e47b61-e462-4f01-91bc-2261fabee9e3');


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


