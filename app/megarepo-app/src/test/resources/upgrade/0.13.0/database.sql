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
	('e1797d60-48b6-4a6f-a712-a1ce154fcd02', '05b92d6a-e07f-4653-86fb-4d960b6fe9ae', '8398a9c9-6b94-45ce-a8ee-5aaa5d7237c4', 'nuget', 'v3-flatcontainer/upgrade.library/1.0.0/upgrade.library.nuspec', 'nuget-hosted@vol-401/chap-088/d725f4ed-81e6-45b0-9eed-cb5f09ba2ef8', 'application/xml', 245, '219bf8c11e30a5fd502e91cf78417d7c', 'b2f88df20b0dc40a5439fcc2f027690b3272218a', '282f09924e085752f5e50f932c3999bad88cd212b01f42c27dd6a8e0b061a2ca', 'c2203b2593299a725a1a5ae9009e4e6c7756d897a2d21e5e058bc7dec4e5c91b950ded97578771e4af8bd7f4b6221c6ecd486a43a5db54e18bfa0254033ce5d7', false, NULL, '2026-12-30 23:41:04.941115+00', 'deployer', '127.0.0.1', '{}', '2026-12-30 23:41:04.941115+00', '2026-12-30 23:41:04.941115+00'),
	('36c3a354-5cd2-4052-8e52-4be73cc1ad78', '78e71496-8e8c-4557-829b-5ac9913d6e9e', 'c5c3e676-7ed6-42b8-93d0-805e01eca5d5', 'maven2', 'com/example/upgrade/library/1.0.0/library-1.0.0.pom', 'maven-releases@vol-763/chap-423/f92a3f21-6c09-4041-aee0-5bb495756507', 'application/xml', 189, '72255956eda78fe9aecafac55f6db8ab', '8ef02caffdffba9327f45d2c486e1de0b4f97a4c', '518d3cdd9315154a5afd78343ffcda000d74d175bff7dc4a348f1bc99bd85f96', '8a0f2086aa8e364db2057e5c67e9c7a0b35d39fe40e372ad28b63ba6d98c13bf05034bf89789027168a4a9bdb583ea327d430b190e682813380166074cd08d54', false, '2026-12-30 23:41:07.979436+00', '2026-12-30 23:41:04.568349+00', 'deployer', '127.0.0.1', '{}', '2026-12-30 23:41:04.568349+00', '2026-12-30 23:41:04.568349+00'),
	('ba2f0955-8836-4750-8e54-bd78bbabc6c3', 'fbb07b0c-e8d2-4951-a34c-99e49a6a1449', 'f31925aa-c8d6-4b4a-ad3a-b8287bf64b53', 'maven2', 'com/example/upgrade/library/1.1.0-SNAPSHOT/library-1.1.0-20260101.120000-1.jar', 'maven-snapshots@vol-933/chap-899/0c813cbc-610b-40c0-afd2-f907d73d14b0', 'application/octet-stream', 275, 'c29398874c3417c02086ecabf1b51e36', 'b8f08b534232f68213d4a3b14fc3f6497763aab1', 'ac3f6aee59b1869baf025e77302302aaa803c8db27ca34e8f685933618bcff3d', '71a13f50ad2bb0eb2fa4747a8ce8cac3e5e379437c3ba38630403eac2b2567902172da349a468aa5e4bd1284dc2b4d976f15af18e308585b39a5117ccab93e8d', false, '2026-12-30 23:41:07.989785+00', '2026-12-30 23:41:04.588316+00', 'deployer', '127.0.0.1', '{}', '2026-12-30 23:41:04.588316+00', '2026-12-30 23:41:04.588316+00'),
	('439671ec-bb82-40bc-9a86-7e9819ac1812', 'fbb07b0c-e8d2-4951-a34c-99e49a6a1449', 'f31925aa-c8d6-4b4a-ad3a-b8287bf64b53', 'maven2', 'com/example/upgrade/library/1.1.0-SNAPSHOT/library-1.1.0-20260101.120000-1.pom', 'maven-snapshots@vol-933/chap-899/b5bd2463-b5d8-4260-b39f-c83dd4d1a78a', 'application/xml', 198, '2dbbe998b4d8f86b97e185513495a6ed', '6d9ebc9945db26667eb55f38a542931d8b9dffe6', 'cbe2cb98fdcb4bfb2b8429db85688dcaf3c27db64f3d31722027595386889655', 'cc13cb4d01a2e2e9535f73c17f4906dc3fa255e25806f31ba309721685ab7f7285c38a36736b57c285a5d9d37a06cd99237c8644a8a463e034cd2df44de9081f', false, '2026-12-30 23:41:07.999151+00', '2026-12-30 23:41:04.601338+00', 'deployer', '127.0.0.1', '{}', '2026-12-30 23:41:04.601338+00', '2026-12-30 23:41:04.601338+00'),
	('000d96b8-e371-4049-be42-405d500939e9', '14f1f495-d52d-4ccb-961d-a7d636b04fa8', 'ed2ad63d-7ab9-48cb-a12e-8c236628f822', 'maven2', 'com/example/upgrade/library/2.0.0/library-2.0.0.jar', 'team@vol-746/chap-979/800dbaa9-683b-4fdc-8dc4-8b6f2d2f4e49', 'application/octet-stream', 266, 'acc37315fc8e18362ef116bafa60ec4e', '5ae8e2ebd4a46e753c55603da6957b143e3732bf', '0207e10831351a4832dd8e3ca832227453d868ba43481ddab2fd083d3583fc53', '180000ec6f6d035b40c821547ad52e9f2d516bc9329181c39b5dcb929bd6a6214c1e114ae7871170cf9f83b0e97c615d7b5e0b7641c69174949680de27c9a09c', false, '2026-12-30 23:41:08.010338+00', '2026-12-30 23:41:04.619313+00', 'deployer', '127.0.0.1', '{}', '2026-12-30 23:41:04.619313+00', '2026-12-30 23:41:04.619313+00'),
	('d7cffabf-3a5d-43a7-a959-4bfc45a07449', '14f1f495-d52d-4ccb-961d-a7d636b04fa8', 'ed2ad63d-7ab9-48cb-a12e-8c236628f822', 'maven2', 'com/example/upgrade/library/2.0.0/library-2.0.0.pom', 'team@vol-746/chap-979/4ed89ec1-ff14-43d2-b1dd-cfaf57eb1813', 'application/xml', 189, '7fc583362bdd7d83e2f4ff097c3a8305', 'dc7a950a26d2b7daf49d6ae0ec375a35f0c5500f', '0318f77664761d84144bd9445518e8ed414dda22ff655a48b55f768718b3a5a0', '4d767eb461e61684593f6e1c5c6bbe64b666ff251138bb5d8365c9400f8f83c9238e7b5c70298b97e389c495920f2d341f7e97f90b3efef93c177950a6707df9', false, '2026-12-30 23:41:08.018492+00', '2026-12-30 23:41:04.633568+00', 'deployer', '127.0.0.1', '{}', '2026-12-30 23:41:04.633568+00', '2026-12-30 23:41:04.633568+00'),
	('72175ab6-4a75-414b-8f3b-16dd3a5d855e', 'd2d9e89c-ab47-4eaf-8776-81a49e588997', '80c3ee4f-b8f1-48e1-940f-b6e59bd0a8ce', 'npm', '-/upgrade-library-1.0.0.tgz', 'npm-hosted@vol-240/chap-496/966dd130-8792-411d-886d-419a48a77e14', 'application/gzip', 206, '56ac02a5b359c0433f08821de02be887', 'd497b9b11378f2b3a8f02688ed3bb04c555c8dd1', '414a4dfb58aaa8ec8aee8717ffc17d64773c4dd426f7b0beb0f20e3190fa4307', 'b464ebf0dbb74d3ac1f20eb344f8fbd0ab167ab602f5d630f63bd58549b447ea5f6e8164bb272a5f11ba1bfb687bae8e224116873cb8190646f3b9013b841976', false, '2026-12-30 23:41:08.043381+00', '2026-12-30 23:41:04.678165+00', 'deployer', '127.0.0.1', '{}', '2026-12-30 23:41:04.678165+00', '2026-12-30 23:41:04.678165+00'),
	('3c9fb2e2-949b-4e2f-8706-b4006424cf68', 'd2d9e89c-ab47-4eaf-8776-81a49e588997', '052d8761-b3ff-4444-90f7-ae7a6a2ea488', 'npm', '-/upgrade-library-1.1.0.tgz', 'npm-hosted@vol-240/chap-496/a47a1358-482f-4917-aba1-c67fa78872cd', 'application/gzip', 206, '3edc0748e9289c1ee02402e85ce5dc1e', '7705486589674d5265f0e92b09e5c1151408aef8', '6670b677fec78d7f3d5ab0017256c293b4996a8c5184f23680b53e70a271122f', '838a3580a0fb8cd309e98514072d87eac780fe13b968ef96db0d6f02be457d19635eb94c9f8180bfb65e4b6077d8649bfe83fb70456c9c6757249b7a667791b3', false, '2026-12-30 23:41:08.070107+00', '2026-12-30 23:41:04.725381+00', 'deployer', '127.0.0.1', '{}', '2026-12-30 23:41:04.725381+00', '2026-12-30 23:41:04.725381+00'),
	('e3026428-ed5f-40b7-a185-d5a5063bbb8f', 'd2d9e89c-ab47-4eaf-8776-81a49e588997', 'd96239b7-d95a-4acb-9a89-9f8f5b40dd5f', 'npm', '@upgrade/scoped/-/scoped-1.0.0.tgz', 'npm-hosted@vol-240/chap-496/8cec70c3-996c-47ef-b129-a2d2851eda33', 'application/gzip', 206, '92f3eb92658b26ca9c449b0eeca18eef', '9df9f7086dd11a68a12fd3dc86cdff15d848c194', 'c64e9266cba49d3986682e1f2da597c85f22160d339d4bf4efdb564f83706628', 'e29b927bf84eaf19231b67bc3395e1fcbd693391d7af1b7cd80149171935ae4d4926487e90fd6c4758e0071332c3910eb70c0d0a7da4f543a63710a89909c752', false, '2026-12-30 23:41:08.07916+00', '2026-12-30 23:41:04.782871+00', 'deployer', '127.0.0.1', '{}', '2026-12-30 23:41:04.782871+00', '2026-12-30 23:41:04.782871+00'),
	('fac4545f-db13-44a4-b3b1-480b61da13f7', '6ea9658a-59d2-440c-95cc-ef09466eeb17', 'ad542c9a-4266-44d2-9bcd-b5d70e1ffae6', 'pypi', 'packages/upgrade_library-1.0.0-py3-none-any.whl', 'pypi-hosted@vol-716/chap-932/7d584194-dd82-4fb9-abdc-9dc3ba6f12aa', 'application/octet-stream', 367, 'bbca5a4e3b571e4f5591003cbe4af6a5', 'bf2675ddd6fb282a519d433cf2aca506f68f2304', 'c94d409dd1798f1f56418239152657d8a51036651c0830eae0c044e90eaa1f2f', '3d5526860cd2742afac5fd0cc49a301d9d8a098be4da979b93ea121e3d6969ba99c5a1161da232e867816c6a8a7c9dbde9f3588fa856b43d9b9a483bb55a64e4', false, '2026-12-30 23:41:08.085824+00', '2026-12-30 23:41:04.826448+00', 'deployer', '127.0.0.1', '{}', '2026-12-30 23:41:04.826448+00', '2026-12-30 23:41:04.826448+00'),
	('100b8b1e-dc12-418c-83a8-984fd5344c39', '05b92d6a-e07f-4653-86fb-4d960b6fe9ae', '8398a9c9-6b94-45ce-a8ee-5aaa5d7237c4', 'nuget', 'v3-flatcontainer/upgrade.library/1.0.0/upgrade.library.1.0.0.nupkg', 'nuget-hosted@vol-401/chap-088/9d4b00ba-b9e1-4a2d-a2e8-9852389ccb00', 'application/zip', 507, 'e980e1b83e2815b14b62e86a9755e6f4', '9c38fc95add2f835c7d5d5f2b16dda072ae6ca45', '7bdb1f2754d03884c6340287b3430040ed1a0c7ef4242456bf13dfd7765445d1', '546d1e30d6340947c5a869c133c10d07151e100cb3426142295f02c31f2a7a1eed74fccd4dbddb06d1085e272cfc48dad3165649312e8cddf104e38758483102', false, '2026-12-30 23:41:08.094073+00', '2026-12-30 23:41:04.941115+00', 'deployer', '127.0.0.1', '{}', '2026-12-30 23:41:04.941115+00', '2026-12-30 23:41:04.941115+00'),
	('90ca91c7-6bbe-4fe9-8805-be585b5c29f2', 'fa502d8b-3408-4137-933f-81d67e3c7d4e', 'f4a80f8f-a98c-440e-9498-4796fce6356e', 'raw', 'docs/every-byte.bin', 'team@vol-746/chap-979/accc188c-de89-4141-b789-a76c4efd7b62', 'application/octet-stream', 256, 'e2c865db4162bed963bfaa9ef6ac18f0', '4916d6bdb7f78e6803698cab32d1586ea457dfc8', '40aff2e9d2d8922e47afd4648e6967497158785fbd1da870e7110266bf944880', '1e7b80bc8edc552c8feeb2780e111477e5bc70465fac1a77b29b35980c3f0ce4a036a6c9462036824bd56801e62af7e9feba5c22ed8a5af877bf7de117dcac6d', false, '2026-12-30 23:41:08.101114+00', '2026-12-30 23:41:04.96062+00', 'deployer', '127.0.0.1', '{}', '2026-12-30 23:41:04.96062+00', '2026-12-30 23:41:04.96062+00'),
	('c3df9879-6772-40f1-bdaa-057f48c698a4', '3cecb7a3-798e-4077-a266-ad10fab0c104', '10401a6c-7988-4dd6-b10e-396d76b047a4', 'raw', 'hello.txt', 'raw-hosted@vol-466/chap-208/541929ab-af97-4c19-9f70-51d21846147a', 'text/plain', 30, '1f2fde9fa86c855915c5d5635bb4f1d7', 'e53a400df6b92b2813aed3f47560803cb253b12e', '958c0c961c4931801379eb9f4b0b6a2ea8ca0a1a9949d1ab210854d732910e55', '532981ccc142be732502929ad55aedc117471105c7775f1566b2fb0493574c9924cd4831699dfa3de1dc22ffb61bc8b2f9b81fd40931a27ebad30143e5d91bd2', false, '2026-12-30 23:41:08.10828+00', '2026-12-30 23:41:04.979498+00', 'deployer', '127.0.0.1', '{}', '2026-12-30 23:41:04.979498+00', '2026-12-30 23:41:04.979498+00'),
	('a45ef7da-9a49-4cd1-9f62-fc41f65b7fda', '768e8a43-98d6-432d-8d57-cdf2676af7e5', NULL, 'docker', 'v2/team/app/blobs/sha256:519bbf4427ce65cd05f107f39ad9b781e44ef756339f8343303f898f41e110d0', 'docker-hosted@vol-732/chap-103/7e2bd976-2330-4d27-8b21-a967995e0de9', 'application/octet-stream', 86, NULL, NULL, '519bbf4427ce65cd05f107f39ad9b781e44ef756339f8343303f898f41e110d0', NULL, false, NULL, '2026-12-30 23:41:05.007814+00', 'deployer', '127.0.0.1', '{}', '2026-12-30 23:41:05.007814+00', '2026-12-30 23:41:05.03873+00'),
	('4c88ecb3-54e9-4d39-8527-722dbdeccb79', '768e8a43-98d6-432d-8d57-cdf2676af7e5', NULL, 'docker', 'v2/team/app/blobs/sha256:c7cf8a21d73c41a0402d188ecf4efee638050f191458db4e722a72cb5d8a3506', 'docker-hosted@vol-732/chap-103/4fcd42a6-a0ef-47bd-b7d7-42cf73092742', 'application/octet-stream', 108, NULL, NULL, 'c7cf8a21d73c41a0402d188ecf4efee638050f191458db4e722a72cb5d8a3506', NULL, false, NULL, '2026-12-30 23:41:05.023356+00', 'deployer', '127.0.0.1', '{}', '2026-12-30 23:41:05.023356+00', '2026-12-30 23:41:05.03873+00'),
	('e2e18149-8334-4f1a-8d21-270b13949be5', '78e71496-8e8c-4557-829b-5ac9913d6e9e', 'c5c3e676-7ed6-42b8-93d0-805e01eca5d5', 'maven2', 'com/example/upgrade/library/1.0.0/library-1.0.0.jar', 'maven-releases@vol-763/chap-423/b8b58b7b-6941-4e90-b5e6-10fda4343800', 'application/octet-stream', 266, '530541ffe033805c3e735cbc1970d1e9', 'd203f39514bdb332e382e4b508ed59a2387cddb7', 'b7b6060b3b801e0130da7d4b19aa79ffc07f34156f34e81b2b97d68c26a9e19d', '7697c8d9eb7f8f929e17d3e393d527683ada7c83ced367c88b8efc10f41551898a60f8c5cf101f49c0b43752bc60471d9ece7d9b156b417340d25d16b93c1cd7', false, '2026-12-30 23:41:07.967084+00', '2026-12-30 23:41:04.542973+00', 'deployer', '127.0.0.1', '{}', '2026-12-30 23:41:04.542973+00', '2026-12-30 23:41:04.542973+00'),
	('ed6dfb57-7ca8-429a-85d4-1ab277a2adfc', '768e8a43-98d6-432d-8d57-cdf2676af7e5', NULL, 'docker', 'v2/team/app/manifests/sha256:be969aa2b8288f2b24ee672546c20be56af2d9f656529021cd6d662eafd6c819', 'docker-hosted@vol-732/chap-103/9d212074-5c68-4081-b067-960e9f098824', 'application/vnd.docker.distribution.manifest.v2+json', 439, NULL, NULL, 'be969aa2b8288f2b24ee672546c20be56af2d9f656529021cd6d662eafd6c819', NULL, false, '2026-12-30 23:41:08.135275+00', '2026-12-30 23:41:05.03873+00', 'deployer', '127.0.0.1', '{}', '2026-12-30 23:41:05.03873+00', '2026-12-30 23:41:05.03873+00'),
	('d6a6e49c-d285-454c-86f8-a3f609a0cf12', '768e8a43-98d6-432d-8d57-cdf2676af7e5', NULL, 'docker', 'v2/team/app/manifests/1.0', 'docker-hosted@vol-732/chap-103/9d212074-5c68-4081-b067-960e9f098824', 'application/vnd.docker.distribution.manifest.v2+json', 439, NULL, NULL, 'be969aa2b8288f2b24ee672546c20be56af2d9f656529021cd6d662eafd6c819', NULL, false, '2026-12-30 23:41:08.135275+00', '2026-12-30 23:41:05.03873+00', 'deployer', '127.0.0.1', '{}', '2026-12-30 23:41:05.03873+00', '2026-12-30 23:41:05.03873+00'),
	('7fe079a4-e820-4984-9b88-1fec2f8176de', '8c249ad9-8a77-4849-b521-c706ff3eee25', '7303df0e-8dd8-4e9d-9370-63d8bbb02601', 'maven2', 'aopalliance/aopalliance/1.0/aopalliance-1.0.pom', 'team@vol-746/chap-979/24fabb00-63ce-4135-803e-7e685416a5f4', 'text/xml', 363, '9888dc04fe79d5afcf43e2697691fff9', '5128a2b0efbba460a1178d07773618e0986ea152', '26e82330157d6b844b67a8064945e206581e772977183e3e31fec6058aa9a59b', 'e15970e4dfe9a5df2d105a5f220f9950b0932e3e3d50534098e21ba2a602da375ecc17e5c0e54af8cf120da50c9148e749ed87e5153353b53bf92f8fced47425', false, '2026-12-30 23:41:08.158076+00', '2026-12-30 23:41:06.59337+00', 'proxy', NULL, '{}', '2026-12-30 23:41:06.59337+00', '2026-12-30 23:41:06.59337+00'),
	('5d030318-2cdf-4fe9-b502-a65c11d44a35', 'ebd663ee-bb37-4df8-95c7-0efeff145087', '94553a80-0c95-4044-b75c-3f22be4d1324', 'maven2', 'aopalliance/aopalliance/1.0/aopalliance-1.0.jar', 'maven-central@vol-731/chap-636/3ef8fc1f-4550-4a8a-bc8b-a4b1482367a4', 'application/java-archive', 4467, '04177054e180d09e3998808efa0401c7', '0235ba8b489512805ac13a8f9ea77a1ca5ebe3e8', '0addec670fedcd3f113c5c8091d783280d23f75e3acb841b61a9cdb079376a08', '3f44a932d8c00cfeee2eb057bcd7c301a2d029063e0a916e1e20b3aec4877d19d67a2fd8aaf58fa2d5a00133d1602128a7f50912ffb6cabc7b0fdc7fbda3f8a1', false, '2026-12-30 23:41:08.142118+00', '2026-12-30 23:41:06.123854+00', 'proxy', NULL, '{}', '2026-12-30 23:41:06.123854+00', '2026-12-30 23:41:06.123854+00'),
	('ce3cec2b-5b5b-4b8a-a008-bf893ea84a3a', 'd214ed53-af8a-41c1-8ef5-701ae952a31c', 'db7d8101-507b-4cb1-953f-6fdf9075d65c', 'maven2', 'aopalliance/aopalliance/1.0/aopalliance-1.0.jar', 'team@vol-746/chap-979/8302b107-b5fe-498e-ad6d-075cf126de71', 'application/java-archive', 4467, '04177054e180d09e3998808efa0401c7', '0235ba8b489512805ac13a8f9ea77a1ca5ebe3e8', '0addec670fedcd3f113c5c8091d783280d23f75e3acb841b61a9cdb079376a08', '3f44a932d8c00cfeee2eb057bcd7c301a2d029063e0a916e1e20b3aec4877d19d67a2fd8aaf58fa2d5a00133d1602128a7f50912ffb6cabc7b0fdc7fbda3f8a1', false, '2026-12-30 23:41:08.148502+00', '2026-12-30 23:41:06.21088+00', 'proxy', NULL, '{}', '2026-12-30 23:41:06.21088+00', '2026-12-30 23:41:06.21088+00');


--
-- Data for Name: audit_log; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.audit_log VALUES
	(1, '2026-12-30 23:41:04.553311+00', 'deployer', 'UPLOAD', 'maven-releases', 'com/example/upgrade/library/1.0.0/library-1.0.0.jar', NULL, 266, '127.0.0.1', 'maven2', NULL),
	(2, '2026-12-30 23:41:04.570798+00', 'deployer', 'UPLOAD', 'maven-releases', 'com/example/upgrade/library/1.0.0/library-1.0.0.pom', NULL, 189, '127.0.0.1', 'maven2', NULL),
	(3, '2026-12-30 23:41:04.590565+00', 'deployer', 'UPLOAD', 'maven-snapshots', 'com/example/upgrade/library/1.1.0-SNAPSHOT/library-1.1.0-20260101.120000-1.jar', NULL, 275, '127.0.0.1', 'maven2', NULL),
	(4, '2026-12-30 23:41:04.603134+00', 'deployer', 'UPLOAD', 'maven-snapshots', 'com/example/upgrade/library/1.1.0-SNAPSHOT/library-1.1.0-20260101.120000-1.pom', NULL, 198, '127.0.0.1', 'maven2', NULL),
	(5, '2026-12-30 23:41:04.621552+00', 'deployer', 'UPLOAD', 'team-releases', 'com/example/upgrade/library/2.0.0/library-2.0.0.jar', NULL, 266, '127.0.0.1', 'maven2', NULL),
	(6, '2026-12-30 23:41:04.635874+00', 'deployer', 'UPLOAD', 'team-releases', 'com/example/upgrade/library/2.0.0/library-2.0.0.pom', NULL, 189, '127.0.0.1', 'maven2', NULL),
	(7, '2026-12-30 23:41:04.684378+00', 'deployer', 'UPLOAD', 'npm-hosted', 'upgrade-library', NULL, 742, '127.0.0.1', 'npm', NULL),
	(8, '2026-12-30 23:41:04.708282+00', 'deployer', 'DOWNLOAD', 'npm-hosted', 'upgrade-library', NULL, 623, '127.0.0.1', 'npm', 20),
	(9, '2026-12-30 23:41:04.728005+00', 'deployer', 'UPLOAD', 'npm-hosted', 'upgrade-library', NULL, 742, '127.0.0.1', 'npm', NULL),
	(10, '2026-12-30 23:41:04.744839+00', 'deployer', 'DOWNLOAD', 'npm-hosted', 'upgrade-library', NULL, 1018, '127.0.0.1', 'npm', 13),
	(11, '2026-12-30 23:41:04.78572+00', 'deployer', 'UPLOAD', 'npm-hosted', '@upgrade/scoped', NULL, 726, '127.0.0.1', 'npm', NULL),
	(12, '2026-12-30 23:41:04.796843+00', 'deployer', 'DOWNLOAD', 'npm-hosted', '@upgrade/scoped', NULL, 630, '127.0.0.1', 'npm', 8),
	(13, '2026-12-30 23:41:04.887033+00', 'deployer', 'UPLOAD', 'pypi-hosted', '', NULL, 910, '127.0.0.1', 'pypi', NULL),
	(14, '2026-12-30 23:41:04.948461+00', 'deployer', 'UPLOAD', 'nuget-hosted', 'api/v2/package', NULL, 677, '127.0.0.1', 'nuget', NULL),
	(15, '2026-12-30 23:41:04.962383+00', 'deployer', 'UPLOAD', 'team-files', 'docs/every-byte.bin', NULL, 256, '127.0.0.1', 'raw', NULL),
	(16, '2026-12-30 23:41:04.981783+00', 'deployer', 'UPLOAD', 'raw-hosted', 'hello.txt', NULL, 30, '127.0.0.1', 'raw', NULL),
	(17, '2026-12-30 23:41:05.009952+00', 'deployer', 'UPLOAD', 'docker-hosted', 'v2/team/app/blobs/uploads/79b58fb6-ec59-4ad4-adcb-fefe2ea6b849', NULL, 86, '127.0.0.1', 'docker', NULL),
	(18, '2026-12-30 23:41:05.024725+00', 'deployer', 'UPLOAD', 'docker-hosted', 'v2/team/app/blobs/uploads/2e793c75-fee1-40d7-8d10-0246bec644ce', NULL, 108, '127.0.0.1', 'docker', NULL),
	(19, '2026-12-30 23:41:05.045486+00', 'deployer', 'UPLOAD', 'docker-hosted', 'v2/team/app/manifests/1.0', NULL, 439, '127.0.0.1', 'docker', NULL),
	(20, '2026-12-30 23:41:06.136765+00', 'deployer', 'PROXY_FETCH', 'maven-central', 'aopalliance/aopalliance/1.0/aopalliance-1.0.jar', 'https://repo1.maven.org/maven2/aopalliance/aopalliance/1.0/aopalliance-1.0.jar', 4467, '127.0.0.1', 'maven2', 42),
	(21, '2026-12-30 23:41:06.145181+00', 'deployer', 'DOWNLOAD', 'maven-central', 'aopalliance/aopalliance/1.0/aopalliance-1.0.jar', NULL, 4467, '127.0.0.1', 'maven2', 1096),
	(22, '2026-12-30 23:41:06.214214+00', 'deployer', 'PROXY_FETCH', 'partner', 'aopalliance/aopalliance/1.0/aopalliance-1.0.jar', 'https://repo1.maven.org/maven2/aopalliance/aopalliance/1.0/aopalliance-1.0.jar', 4467, '127.0.0.1', 'maven2', 12),
	(23, '2026-12-30 23:41:06.217333+00', 'deployer', 'DOWNLOAD', 'partner', 'aopalliance/aopalliance/1.0/aopalliance-1.0.jar', NULL, 4467, '127.0.0.1', 'maven2', 68),
	(24, '2026-12-30 23:41:06.595058+00', 'admin', 'PROXY_FETCH', 'guarded', 'aopalliance/aopalliance/1.0/aopalliance-1.0.pom', 'https://repo1.maven.org/maven2/aopalliance/aopalliance/1.0/aopalliance-1.0.pom', 363, '127.0.0.1', 'maven2', 9),
	(25, '2026-12-30 23:41:07.970187+00', 'admin', 'DOWNLOAD', 'maven-releases', 'com/example/upgrade/library/1.0.0/library-1.0.0.jar', NULL, 266, '127.0.0.1', 'maven2', 10),
	(26, '2026-12-30 23:41:07.982177+00', 'admin', 'DOWNLOAD', 'maven-releases', 'com/example/upgrade/library/1.0.0/library-1.0.0.pom', NULL, 189, '127.0.0.1', 'maven2', 7),
	(27, '2026-12-30 23:41:07.991972+00', 'admin', 'DOWNLOAD', 'maven-snapshots', 'com/example/upgrade/library/1.1.0-SNAPSHOT/library-1.1.0-20260101.120000-1.jar', NULL, 275, '127.0.0.1', 'maven2', 5),
	(28, '2026-12-30 23:41:08.001028+00', 'admin', 'DOWNLOAD', 'maven-snapshots', 'com/example/upgrade/library/1.1.0-SNAPSHOT/library-1.1.0-20260101.120000-1.pom', NULL, 198, '127.0.0.1', 'maven2', 5),
	(29, '2026-12-30 23:41:08.012855+00', 'admin', 'DOWNLOAD', 'team-releases', 'com/example/upgrade/library/2.0.0/library-2.0.0.jar', NULL, 266, '127.0.0.1', 'maven2', 7),
	(30, '2026-12-30 23:41:08.022052+00', 'admin', 'DOWNLOAD', 'team-releases', 'com/example/upgrade/library/2.0.0/library-2.0.0.pom', NULL, 189, '127.0.0.1', 'maven2', 7),
	(31, '2026-12-30 23:41:08.034908+00', 'admin', 'DOWNLOAD', 'team-maven', 'com/example/upgrade/library/2.0.0/library-2.0.0.jar', NULL, 266, '127.0.0.1', 'maven2', 7),
	(32, '2026-12-30 23:41:08.061142+00', 'admin', 'DOWNLOAD', 'npm-hosted', '-/upgrade-library-1.0.0.tgz', NULL, 206, '127.0.0.1', 'npm', 24),
	(33, '2026-12-30 23:41:08.072963+00', 'admin', 'DOWNLOAD', 'npm-hosted', '-/upgrade-library-1.1.0.tgz', NULL, 206, '127.0.0.1', 'npm', 5),
	(34, '2026-12-30 23:41:08.080427+00', 'admin', 'DOWNLOAD', 'npm-hosted', '@upgrade/scoped/-/scoped-1.0.0.tgz', NULL, 206, '127.0.0.1', 'npm', 4),
	(35, '2026-12-30 23:41:08.087196+00', 'admin', 'DOWNLOAD', 'pypi-hosted', 'packages/upgrade_library-1.0.0-py3-none-any.whl', NULL, 367, '127.0.0.1', 'pypi', 5),
	(36, '2026-12-30 23:41:08.09541+00', 'admin', 'DOWNLOAD', 'nuget-hosted', 'v3-flatcontainer/upgrade.library/1.0.0/upgrade.library.1.0.0.nupkg', NULL, 507, '127.0.0.1', 'nuget', 6),
	(37, '2026-12-30 23:41:08.102824+00', 'admin', 'DOWNLOAD', 'team-files', 'docs/every-byte.bin', NULL, 256, '127.0.0.1', 'raw', 4),
	(38, '2026-12-30 23:41:08.109347+00', 'admin', 'DOWNLOAD', 'raw-hosted', 'hello.txt', NULL, 30, '127.0.0.1', 'raw', 5),
	(39, '2026-12-30 23:41:08.122074+00', 'admin', 'DOWNLOAD', 'docker-hosted', 'v2/team/app/blobs/sha256:519bbf4427ce65cd05f107f39ad9b781e44ef756339f8343303f898f41e110d0', NULL, 86, '127.0.0.1', 'docker', 11),
	(40, '2026-12-30 23:41:08.127451+00', 'admin', 'DOWNLOAD', 'docker-hosted', 'v2/team/app/blobs/sha256:c7cf8a21d73c41a0402d188ecf4efee638050f191458db4e722a72cb5d8a3506', NULL, 108, '127.0.0.1', 'docker', 4),
	(41, '2026-12-30 23:41:08.137167+00', 'admin', 'DOWNLOAD', 'docker-hosted', 'v2/team/app/manifests/1.0', NULL, 439, '127.0.0.1', 'docker', 8),
	(42, '2026-12-30 23:41:08.143562+00', 'admin', 'DOWNLOAD', 'maven-central', 'aopalliance/aopalliance/1.0/aopalliance-1.0.jar', NULL, 4467, '127.0.0.1', 'maven2', 4),
	(43, '2026-12-30 23:41:08.149931+00', 'admin', 'DOWNLOAD', 'partner', 'aopalliance/aopalliance/1.0/aopalliance-1.0.jar', NULL, 4467, '127.0.0.1', 'maven2', 4);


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
	('default', 'file', '{"path": "data/blobs/default"}', 'STARTED', '2026-12-30 23:40:34.283658+00', '2026-12-30 23:40:34.283658+00'),
	('maven-releases', 'File', '{"path": "data/blobs/maven-releases"}', 'STARTED', '2026-12-30 23:40:58.78646+00', '2026-12-30 23:40:58.78646+00'),
	('maven-snapshots', 'File', '{"path": "data/blobs/maven-snapshots"}', 'STARTED', '2026-12-30 23:40:58.812045+00', '2026-12-30 23:40:58.812045+00'),
	('maven-central', 'File', '{"path": "data/blobs/maven-central"}', 'STARTED', '2026-12-30 23:40:58.813976+00', '2026-12-30 23:40:58.813976+00'),
	('maven-public', 'File', '{"path": "data/blobs/maven-public"}', 'STARTED', '2026-12-30 23:40:58.816417+00', '2026-12-30 23:40:58.816417+00'),
	('npm-hosted', 'File', '{"path": "data/blobs/npm-hosted"}', 'STARTED', '2026-12-30 23:40:58.914199+00', '2026-12-30 23:40:58.914199+00'),
	('npm-proxy', 'File', '{"path": "data/blobs/npm-proxy"}', 'STARTED', '2026-12-30 23:40:58.916329+00', '2026-12-30 23:40:58.916329+00'),
	('npm-public', 'File', '{"path": "data/blobs/npm-public"}', 'STARTED', '2026-12-30 23:40:58.918076+00', '2026-12-30 23:40:58.918076+00'),
	('pypi-hosted', 'File', '{"path": "data/blobs/pypi-hosted"}', 'STARTED', '2026-12-30 23:40:58.928276+00', '2026-12-30 23:40:58.928276+00'),
	('pypi-proxy', 'File', '{"path": "data/blobs/pypi-proxy"}', 'STARTED', '2026-12-30 23:40:58.930293+00', '2026-12-30 23:40:58.930293+00'),
	('pypi-public', 'File', '{"path": "data/blobs/pypi-public"}', 'STARTED', '2026-12-30 23:40:58.93201+00', '2026-12-30 23:40:58.93201+00'),
	('nuget-hosted', 'File', '{"path": "data/blobs/nuget-hosted"}', 'STARTED', '2026-12-30 23:40:58.940776+00', '2026-12-30 23:40:58.940776+00'),
	('nuget-proxy', 'File', '{"path": "data/blobs/nuget-proxy"}', 'STARTED', '2026-12-30 23:40:58.942555+00', '2026-12-30 23:40:58.942555+00'),
	('nuget-public', 'File', '{"path": "data/blobs/nuget-public"}', 'STARTED', '2026-12-30 23:40:58.943981+00', '2026-12-30 23:40:58.943981+00'),
	('raw-hosted', 'File', '{"path": "data/blobs/raw-hosted"}', 'STARTED', '2026-12-30 23:40:59.050024+00', '2026-12-30 23:40:59.050024+00'),
	('docker-hosted', 'File', '{"path": "data/blobs/docker-hosted"}', 'STARTED', '2026-12-30 23:40:59.052367+00', '2026-12-30 23:40:59.052367+00'),
	('docker-hub-proxy', 'File', '{"path": "data/blobs/docker-hub-proxy"}', 'STARTED', '2026-12-30 23:40:59.056298+00', '2026-12-30 23:40:59.056298+00'),
	('docker-public', 'File', '{"path": "data/blobs/docker-public"}', 'STARTED', '2026-12-30 23:40:59.058404+00', '2026-12-30 23:40:59.058404+00'),
	('team', 'File', '{"path": "data/blobs/team"}', 'STARTED', '2026-12-30 23:41:03.815207+00', '2026-12-30 23:41:03.815207+00');


--
-- Data for Name: cleanup_policies; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.cleanup_policies VALUES
	('old-snapshots', 'maven2', 'Upgrade test', '{"lastDownloadedDays": 30}', '2026-12-30 23:41:06.679672+00'),
	('unused-files', 'raw', 'Upgrade test', '{"lastDownloaded": 365}', '2026-12-30 23:41:06.79627+00');


--
-- Data for Name: components; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.components VALUES
	('c5c3e676-7ed6-42b8-93d0-805e01eca5d5', '78e71496-8e8c-4557-829b-5ac9913d6e9e', 'maven2', 'com.example.upgrade', 'library', '1.0.0', '{}', '2026-12-30 23:41:04.542973+00', '2026-12-30 23:41:04.542973+00'),
	('f31925aa-c8d6-4b4a-ad3a-b8287bf64b53', 'fbb07b0c-e8d2-4951-a34c-99e49a6a1449', 'maven2', 'com.example.upgrade', 'library', '1.1.0-SNAPSHOT', '{}', '2026-12-30 23:41:04.588316+00', '2026-12-30 23:41:04.588316+00'),
	('ed2ad63d-7ab9-48cb-a12e-8c236628f822', '14f1f495-d52d-4ccb-961d-a7d636b04fa8', 'maven2', 'com.example.upgrade', 'library', '2.0.0', '{}', '2026-12-30 23:41:04.619313+00', '2026-12-30 23:41:04.619313+00'),
	('80c3ee4f-b8f1-48e1-940f-b6e59bd0a8ce', 'd2d9e89c-ab47-4eaf-8776-81a49e588997', 'npm', NULL, 'upgrade-library', '1.0.0', '{"manifest": {"main": "index.js", "name": "upgrade-library", "version": "1.0.0"}}', '2026-12-30 23:41:04.678165+00', '2026-12-30 23:41:04.678165+00'),
	('052d8761-b3ff-4444-90f7-ae7a6a2ea488', 'd2d9e89c-ab47-4eaf-8776-81a49e588997', 'npm', NULL, 'upgrade-library', '1.1.0', '{"manifest": {"main": "index.js", "name": "upgrade-library", "version": "1.1.0"}}', '2026-12-30 23:41:04.725381+00', '2026-12-30 23:41:04.725381+00'),
	('d96239b7-d95a-4acb-9a89-9f8f5b40dd5f', 'd2d9e89c-ab47-4eaf-8776-81a49e588997', 'npm', '@upgrade', 'scoped', '1.0.0', '{"manifest": {"main": "index.js", "name": "@upgrade/scoped", "version": "1.0.0"}}', '2026-12-30 23:41:04.782871+00', '2026-12-30 23:41:04.782871+00'),
	('ad542c9a-4266-44d2-9bcd-b5d70e1ffae6', '6ea9658a-59d2-440c-95cc-ef09466eeb17', 'pypi', NULL, 'upgrade-library', '1.0.0', '{}', '2026-12-30 23:41:04.826448+00', '2026-12-30 23:41:04.826448+00'),
	('8398a9c9-6b94-45ce-a8ee-5aaa5d7237c4', '05b92d6a-e07f-4653-86fb-4d960b6fe9ae', 'nuget', NULL, 'upgrade.library', '1.0.0', '{"authors": "upgrade-test", "originalId": "Upgrade.Library", "description": "Upgrade test", "dependencies": "[]", "originalVersion": "1.0.0"}', '2026-12-30 23:41:04.941115+00', '2026-12-30 23:41:04.941115+00'),
	('f4a80f8f-a98c-440e-9498-4796fce6356e', 'fa502d8b-3408-4137-933f-81d67e3c7d4e', 'raw', 'docs', 'every-byte.bin', '1', '{}', '2026-12-30 23:41:04.96062+00', '2026-12-30 23:41:04.96062+00'),
	('10401a6c-7988-4dd6-b10e-396d76b047a4', '3cecb7a3-798e-4077-a266-ad10fab0c104', 'raw', NULL, 'hello.txt', '1', '{}', '2026-12-30 23:41:04.979498+00', '2026-12-30 23:41:04.979498+00'),
	('ee27eb7e-0a7e-4404-a474-71ddf1c79b7f', '768e8a43-98d6-432d-8d57-cdf2676af7e5', 'docker', 'team', 'app', '1.0', '{}', '2026-12-30 23:41:05.03873+00', '2026-12-30 23:41:05.03873+00'),
	('94553a80-0c95-4044-b75c-3f22be4d1324', 'ebd663ee-bb37-4df8-95c7-0efeff145087', 'maven2', 'aopalliance', 'aopalliance', '1.0', '{}', '2026-12-30 23:41:06.123854+00', '2026-12-30 23:41:06.123854+00'),
	('db7d8101-507b-4cb1-953f-6fdf9075d65c', 'd214ed53-af8a-41c1-8ef5-701ae952a31c', 'maven2', 'aopalliance', 'aopalliance', '1.0', '{}', '2026-12-30 23:41:06.21088+00', '2026-12-30 23:41:06.21088+00'),
	('7303df0e-8dd8-4e9d-9370-63d8bbb02601', '8c249ad9-8a77-4849-b521-c706ff3eee25', 'maven2', 'aopalliance', 'aopalliance', '1.0', '{}', '2026-12-30 23:41:06.59337+00', '2026-12-30 23:41:06.59337+00');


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
	('pkg:maven/aopalliance/aopalliance@1.0', 'maven', 'UNKNOWN', NULL, '{}', NULL, NULL, NULL, 0, NULL, '2026-12-30 23:41:06.61628+00', '2026-12-30 23:41:06.61628+00');


--
-- Data for Name: firewall_enforcement_settings; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.firewall_enforcement_settings VALUES
	(1, true, true, '2026-12-30 23:41:06.537763+00', '2026-12-30 23:41:06.538198+00', 'admin');


--
-- Data for Name: firewall_exemption; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: firewall_policy; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.firewall_policy VALUES
	('025bce32-abe4-405e-a876-334ccd3b1f2b', 'Default', 'Blocks components with a critical advisory (CVSS >= 9.0) and components flagged as malicious. Applies to repositories in QUARANTINE mode while firewall enforcement is switched on.', true, '2026-12-30 23:40:34.830699+00', 'system'),
	('28c8f87f-24c6-40c3-9a18-c1a74b959e0f', 'Nothing unknown', 'Upgrade test', false, '2026-12-30 23:41:06.385539+00', 'admin');


--
-- Data for Name: firewall_policy_rule; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.firewall_policy_rule VALUES
	('e6d9210c-3868-4f66-a0f6-de449c1d3f62', '025bce32-abe4-405e-a876-334ccd3b1f2b', 'CVSS_THRESHOLD', 'BLOCK', '{"minScore": 9.0}', true),
	('627644c7-a638-4aac-974b-de9afd8a8d18', '025bce32-abe4-405e-a876-334ccd3b1f2b', 'KNOWN_MALICIOUS', 'BLOCK', '{}', true),
	('5ad49e99-d59b-408c-8e3f-6a6487810914', '28c8f87f-24c6-40c3-9a18-c1a74b959e0f', 'UNKNOWN_COMPONENT', 'BLOCK', '{}', true),
	('38f3ce88-ce48-4161-af23-d6907c226a02', '28c8f87f-24c6-40c3-9a18-c1a74b959e0f', 'CVSS_THRESHOLD', 'WARN', '{"minScore": 7.5}', false);


--
-- Data for Name: firewall_quarantine; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.firewall_quarantine VALUES
	('56708223-37cd-4913-bd10-6ac4a284c59c', '8c249ad9-8a77-4849-b521-c706ff3eee25', 'guarded', 'pkg:maven/aopalliance/aopalliance@1.0', NULL, 'aopalliance/aopalliance/1.0/aopalliance-1.0.pom', NULL, 'QUARANTINED', 'UNKNOWN_COMPONENT', NULL, '28c8f87f-24c6-40c3-9a18-c1a74b959e0f', '{"path": "aopalliance/aopalliance/1.0/aopalliance-1.0.pom", "rules": [{"action": "BLOCK", "reason": "no advisory source has any entry for pkg:maven/aopalliance/aopalliance@1.0", "ruleType": "UNKNOWN_COMPONENT"}], "outcome": "CLEAN", "request": {"user": "admin", "method": "GET", "clientIp": "127.0.0.1"}, "policyName": "Nothing unknown", "componentKey": "pkg:maven/aopalliance/aopalliance@1.0", "decisionReason": "QUARANTINED"}', '2026-12-30 23:41:06.630944+00', '2026-12-30 23:41:08.165912+00', 2, NULL, '2026-12-30 23:41:06.630944+00', NULL, NULL, NULL, NULL, '2026-12-30 23:41:06.630944+00', '2026-12-30 23:41:06.630944+00');


--
-- Data for Name: firewall_repository_config; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.firewall_repository_config VALUES
	('8c249ad9-8a77-4849-b521-c706ff3eee25', 'QUARANTINE', '28c8f87f-24c6-40c3-9a18-c1a74b959e0f', 'FAIL_CLOSED', '2026-12-30 23:41:06.48161+00', '2026-12-30 23:41:06.520618+00');


--
-- Data for Name: firewall_violation; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.firewall_violation VALUES
	(1, '8c249ad9-8a77-4849-b521-c706ff3eee25', 'guarded', 'pkg:maven/aopalliance/aopalliance@1.0', '28c8f87f-24c6-40c3-9a18-c1a74b959e0f', 'UNKNOWN_COMPONENT', 'BLOCK', '{}', '2026-12-30 23:41:06.639481+00', '{"ip": "127.0.0.1", "mode": "QUARANTINE", "path": "aopalliance/aopalliance/1.0/aopalliance-1.0.pom", "rule": "UNKNOWN_COMPONENT", "user": "admin", "phase": "enforcement", "method": "GET", "policy": "Nothing unknown", "blocked": true, "sources": [], "decision": "QUARANTINED", "enforced": true, "exempted": false, "failMode": "FAIL_CLOSED", "findings": [], "undecided": false, "confidence": null, "modeSource": "repository-config", "ruleAction": "BLOCK", "ruleReason": "no advisory source has any entry for pkg:maven/aopalliance/aopalliance@1.0", "preExisting": false, "quarantined": true, "findingCount": 0, "quarantineId": "56708223-37cd-4913-bd10-6ac4a284c59c", "failModeApplied": false, "assignedPolicyId": "28c8f87f-24c6-40c3-9a18-c1a74b959e0f", "nextEvaluationAt": "2026-12-30T23:41:06.630944Z", "quarantineReason": "UNKNOWN_COMPONENT", "enforcementDeferred": false}');


--
-- Data for Name: flyway_schema_history; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.flyway_schema_history VALUES
	(1, '1', 'initial schema', 'SQL', 'V1__initial_schema.sql', -408607876, 'megarepo', '2026-12-31 00:40:34.162287', 88, true),
	(2, '2', 'seed default data', 'SQL', 'V2__seed_default_data.sql', 1848789643, 'megarepo', '2026-12-31 00:40:34.27792', 63, true),
	(3, '3', 'fix admin password', 'SQL', 'V3__fix_admin_password.sql', 205642938, 'megarepo', '2026-12-31 00:40:34.421931', 8, true),
	(4, '4', 'audit log', 'SQL', 'V4__audit_log.sql', 2060672486, 'megarepo', '2026-12-31 00:40:34.434908', 11, true),
	(5, '5', 'ldap servers', 'SQL', 'V5__ldap_servers.sql', -1898986587, 'megarepo', '2026-12-31 00:40:34.452048', 16, true),
	(6, '6', 'ssl certificates', 'SQL', 'V6__ssl_certificates.sql', 1908406901, 'megarepo', '2026-12-31 00:40:34.482048', 3, true),
	(7, '7', 'add nx viewer role', 'SQL', 'V7__add_nx_viewer_role.sql', -292269773, 'megarepo', '2026-12-31 00:40:34.489593', 1, true),
	(8, '8', 'nvd firewall', 'SQL', 'V8__nvd_firewall.sql', 1546130384, 'megarepo', '2026-12-31 00:40:34.494847', 21, true),
	(9, '9', 'fix maven format string', 'SQL', 'V9__fix_maven_format_string.sql', 1148310618, 'megarepo', '2026-12-31 00:40:34.521294', 4, true),
	(10, '10', 'outbound proxy settings', 'SQL', 'V10__outbound_proxy_settings.sql', 1126607902, 'megarepo', '2026-12-31 00:40:34.528971', 3, true),
	(11, '11', 'firewall policies', 'SQL', 'V11__firewall_policies.sql', -180926744, 'megarepo', '2026-12-31 00:40:34.536033', 125, true),
	(12, '12', 'firewall advisories', 'SQL', 'V12__firewall_advisories.sql', -801022850, 'megarepo', '2026-12-31 00:40:34.734671', 17, true),
	(13, '13', 'firewall violations', 'SQL', 'V13__firewall_violations.sql', 906803202, 'megarepo', '2026-12-31 00:40:34.765415', 9, true),
	(14, '14', 'advisory affected name index', 'SQL', 'V14__advisory_affected_name_index.sql', 1891181663, 'megarepo', '2026-12-31 00:40:34.784042', 4, true),
	(15, '15', 'advisory sync task', 'SQL', 'V15__advisory_sync_task.sql', 1468125406, 'megarepo', '2026-12-31 00:40:34.807379', 4, true),
	(16, '16', 'firewall enforcement', 'SQL', 'V16__firewall_enforcement.sql', 2113978701, 'megarepo', '2026-12-31 00:40:34.823731', 8, true),
	(17, '17', 'firewall quarantine exemptions', 'SQL', 'V17__firewall_quarantine_exemptions.sql', -447660537, 'megarepo', '2026-12-31 00:40:34.840407', 16, true),
	(18, '18', 'firewall migrate nvd whitelist', 'SQL', 'V18__firewall_migrate_nvd_whitelist.sql', -478895288, 'megarepo', '2026-12-31 00:40:34.86495', 3, true),
	(19, '19', 'firewall phase2 tasks', 'SQL', 'V19__firewall_phase2_tasks.sql', -1291781987, 'megarepo', '2026-12-31 00:40:34.874694', 2, true),
	(20, '20', 'instance secrets', 'SQL', 'V20__instance_secrets.sql', 101653990, 'megarepo', '2026-12-31 00:40:34.881829', 2, true),
	(21, '21', 'retire published passwords', 'SQL', 'V21__retire_published_passwords.sql', -1944279160, 'megarepo', '2026-12-31 00:40:34.891796', 2, true),
	(22, '22', 'unique component coordinates', 'SQL', 'V22__unique_component_coordinates.sql', 1454173432, 'megarepo', '2026-12-31 00:40:34.897563', 86, true),
	(23, '23', 'npm dist tags and write policy', 'SQL', 'V23__npm_dist_tags_and_write_policy.sql', 1036215158, 'megarepo', '2026-12-31 00:40:35.030256', 18, true),
	(24, '24', 'background tasks audit retention user status', 'SQL', 'V24__background_tasks_audit_retention_user_status.sql', 373367228, 'megarepo', '2026-12-31 00:40:35.070014', 3, true),
	(25, '25', 'repository permissions', 'SQL', 'V25__repository_permissions.sql', -1210369622, 'megarepo', '2026-12-31 00:40:35.0799', 3, true),
	(26, '26', 'company network', 'SQL', 'V26__company_network.sql', 718409969, 'megarepo', '2026-12-31 00:40:35.087154', 9, true),
	(27, '27', 'deferred blob deletion', 'SQL', 'V27__deferred_blob_deletion.sql', -1662768568, 'megarepo', '2026-12-31 00:40:35.101078', 6, true);


--
-- Data for Name: group_members; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.group_members VALUES
	('dba72532-2f9a-4a3d-9bfc-76f590ae32bc', '78e71496-8e8c-4557-829b-5ac9913d6e9e', 0),
	('dba72532-2f9a-4a3d-9bfc-76f590ae32bc', 'fbb07b0c-e8d2-4951-a34c-99e49a6a1449', 1),
	('dba72532-2f9a-4a3d-9bfc-76f590ae32bc', 'ebd663ee-bb37-4df8-95c7-0efeff145087', 2),
	('039ecd19-8e64-47f4-8f89-0193e7a555b6', 'd2d9e89c-ab47-4eaf-8776-81a49e588997', 0),
	('039ecd19-8e64-47f4-8f89-0193e7a555b6', '25a70619-2d1e-4d4c-b254-50a8db60107d', 1),
	('b77c8f53-fccd-41e0-86e6-f732141247be', '6ea9658a-59d2-440c-95cc-ef09466eeb17', 0),
	('b77c8f53-fccd-41e0-86e6-f732141247be', '1c9f7499-e9c3-4dbb-bcbf-bba37e9fe292', 1),
	('53d69c6b-efab-4e65-8bbe-c55d9a94b72e', '05b92d6a-e07f-4653-86fb-4d960b6fe9ae', 0),
	('53d69c6b-efab-4e65-8bbe-c55d9a94b72e', 'b69369ff-7bea-45a8-a6bb-2f181af9cef5', 1),
	('84bd6248-b587-4f20-b3d8-6249daa752db', '768e8a43-98d6-432d-8d57-cdf2676af7e5', 0),
	('84bd6248-b587-4f20-b3d8-6249daa752db', 'a7625c7d-5fa4-4fa0-9c99-1fcfc2d87cc6', 1),
	('fd02fdd4-893f-46c4-9e9c-e7d42c400ac4', '14f1f495-d52d-4ccb-961d-a7d636b04fa8', 0),
	('fd02fdd4-893f-46c4-9e9c-e7d42c400ac4', 'ebd663ee-bb37-4df8-95c7-0efeff145087', 1);


--
-- Data for Name: instance_secrets; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.instance_secrets VALUES
	('jwt-signing-secret', 'GQeDiuFELMzisvLO6lIY3hNtMWWja42U7_zLwvrdiGUwjs5sRYodBGRLpvbW0HSB', '2026-12-30 23:40:44.973112+00'),
	('initial-admin-password-hash', '$2a$10$NAGfnurzrBVJgS2XA9kxsO6o5uBq7Kp0Zipok9lkeN6jJcJxi6cVG', '2026-12-30 23:40:57.365539+00');


--
-- Data for Name: known_logins; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.known_logins VALUES
	('admin', '127.0.0.1', '2026-12-30 23:41:00.349954+00'),
	('deployer', '127.0.0.1', '2026-12-30 23:41:04.420574+00');


--
-- Data for Name: ldap_servers; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.ldap_servers VALUES
	('65355da0-dee4-4573-b53b-b1b48bdb9cb1', 'directory', 1, 'ldaps', 'ldap.example.com', 636, 'dc=example,dc=com', 'SIMPLE', 'cn=upgrade-test', 'upgrade-test-ldap', 5, 0, 0, 'ou=people', true, 'inetOrgPerson', 'uid', 'cn', 'mail', false, 'STATIC', NULL, false, NULL, NULL, NULL, NULL, NULL, false, '2026-12-30 23:41:06.752615+00', '2026-12-30 23:41:06.752615+00');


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
	('d2d9e89c-ab47-4eaf-8776-81a49e588997', 'upgrade-library', 'latest', '052d8761-b3ff-4444-90f7-ae7a6a2ea488', '2026-12-30 23:41:04.725381+00'),
	('d2d9e89c-ab47-4eaf-8776-81a49e588997', '@upgrade/scoped', 'latest', 'd96239b7-d95a-4acb-9a89-9f8f5b40dd5f', '2026-12-30 23:41:04.782871+00');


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
	('nx-all', 'wildcard', 'All permissions', true, '{"pattern": "nexus:*"}', '2026-12-30 23:40:34.283658+00'),
	('nx-repository-view-*-*-*', 'repository-view', 'All repository view permissions', true, '{"format": "*", "actions": "*", "repository": "*"}', '2026-12-30 23:40:34.283658+00'),
	('nx-repository-admin-*-*-*', 'repository-admin', 'All repository admin permissions', true, '{"format": "*", "actions": "*", "repository": "*"}', '2026-12-30 23:40:34.283658+00'),
	('nx-blobstores-all', 'application', 'All blob store permissions', true, '{"domain": "blobstores", "actions": "*"}', '2026-12-30 23:40:34.283658+00'),
	('nx-users-all', 'application', 'All user permissions', true, '{"domain": "users", "actions": "*"}', '2026-12-30 23:40:34.283658+00'),
	('nx-roles-all', 'application', 'All role permissions', true, '{"domain": "roles", "actions": "*"}', '2026-12-30 23:40:34.283658+00'),
	('nx-repository-view-*-*-browse', 'repository-view', 'Browse all repositories', true, '{"format": "*", "actions": "browse", "repository": "*"}', '2026-12-30 23:40:34.283658+00'),
	('nx-repository-view-*-*-read', 'repository-view', 'Read all repositories', true, '{"format": "*", "actions": "read", "repository": "*"}', '2026-12-30 23:40:34.283658+00');


--
-- Data for Name: repositories; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.repositories VALUES
	('78e71496-8e8c-4557-829b-5ac9913d6e9e', 'maven-releases', 'maven2', 'HOSTED', true, 'maven-releases', '{"storage": {"writePolicy": "ALLOW_ONCE"}}', '2026-12-30 23:40:58.808283+00', '2026-12-30 23:40:58.808283+00'),
	('fbb07b0c-e8d2-4951-a34c-99e49a6a1449', 'maven-snapshots', 'maven2', 'HOSTED', true, 'maven-snapshots', '{"storage": {"writePolicy": "ALLOW"}}', '2026-12-30 23:40:58.813153+00', '2026-12-30 23:40:58.813153+00'),
	('ebd663ee-bb37-4df8-95c7-0efeff145087', 'maven-central', 'maven2', 'PROXY', true, 'maven-central', '{"proxy": {"remoteUrl": "https://repo1.maven.org/maven2/"}}', '2026-12-30 23:40:58.814972+00', '2026-12-30 23:40:58.814972+00'),
	('dba72532-2f9a-4a3d-9bfc-76f590ae32bc', 'maven-public', 'maven2', 'GROUP', true, 'maven-public', '{"group": {"memberNames": ["maven-releases", "maven-snapshots", "maven-central"]}}', '2026-12-30 23:40:58.817925+00', '2026-12-30 23:40:58.817925+00'),
	('d2d9e89c-ab47-4eaf-8776-81a49e588997', 'npm-hosted', 'npm', 'HOSTED', true, 'npm-hosted', '{"storage": {"writePolicy": "ALLOW_ONCE"}}', '2026-12-30 23:40:58.915476+00', '2026-12-30 23:40:58.915476+00'),
	('25a70619-2d1e-4d4c-b254-50a8db60107d', 'npm-proxy', 'npm', 'PROXY', true, 'npm-proxy', '{"proxy": {"remoteUrl": "https://registry.npmjs.org/"}}', '2026-12-30 23:40:58.917362+00', '2026-12-30 23:40:58.917362+00'),
	('039ecd19-8e64-47f4-8f89-0193e7a555b6', 'npm-public', 'npm', 'GROUP', true, 'npm-public', '{"group": {"memberNames": ["npm-hosted", "npm-proxy"]}}', '2026-12-30 23:40:58.919156+00', '2026-12-30 23:40:58.919156+00'),
	('6ea9658a-59d2-440c-95cc-ef09466eeb17', 'pypi-hosted', 'pypi', 'HOSTED', true, 'pypi-hosted', '{"storage": {"writePolicy": "ALLOW_ONCE"}}', '2026-12-30 23:40:58.929502+00', '2026-12-30 23:40:58.929502+00'),
	('1c9f7499-e9c3-4dbb-bcbf-bba37e9fe292', 'pypi-proxy', 'pypi', 'PROXY', true, 'pypi-proxy', '{"proxy": {"remoteUrl": "https://pypi.org/simple/"}}', '2026-12-30 23:40:58.931375+00', '2026-12-30 23:40:58.931375+00'),
	('b77c8f53-fccd-41e0-86e6-f732141247be', 'pypi-public', 'pypi', 'GROUP', true, 'pypi-public', '{"group": {"memberNames": ["pypi-hosted", "pypi-proxy"]}}', '2026-12-30 23:40:58.932911+00', '2026-12-30 23:40:58.932911+00'),
	('05b92d6a-e07f-4653-86fb-4d960b6fe9ae', 'nuget-hosted', 'nuget', 'HOSTED', true, 'nuget-hosted', '{"storage": {"writePolicy": "ALLOW_ONCE"}}', '2026-12-30 23:40:58.941871+00', '2026-12-30 23:40:58.941871+00'),
	('b69369ff-7bea-45a8-a6bb-2f181af9cef5', 'nuget-proxy', 'nuget', 'PROXY', true, 'nuget-proxy', '{"proxy": {"remoteUrl": "https://api.nuget.org/v3/index.json"}}', '2026-12-30 23:40:58.943421+00', '2026-12-30 23:40:58.943421+00'),
	('53d69c6b-efab-4e65-8bbe-c55d9a94b72e', 'nuget-public', 'nuget', 'GROUP', true, 'nuget-public', '{"group": {"memberNames": ["nuget-hosted", "nuget-proxy"]}}', '2026-12-30 23:40:58.94482+00', '2026-12-30 23:40:58.94482+00'),
	('3cecb7a3-798e-4077-a266-ad10fab0c104', 'raw-hosted', 'raw', 'HOSTED', true, 'raw-hosted', '{"storage": {"writePolicy": "ALLOW"}}', '2026-12-30 23:40:59.051482+00', '2026-12-30 23:40:59.051482+00'),
	('768e8a43-98d6-432d-8d57-cdf2676af7e5', 'docker-hosted', 'docker', 'HOSTED', true, 'docker-hosted', '{"storage": {"writePolicy": "ALLOW"}}', '2026-12-30 23:40:59.05407+00', '2026-12-30 23:40:59.05407+00'),
	('a7625c7d-5fa4-4fa0-9c99-1fcfc2d87cc6', 'docker-hub-proxy', 'docker', 'PROXY', true, 'docker-hub-proxy', '{"proxy": {"remoteUrl": "https://registry-1.docker.io/"}}', '2026-12-30 23:40:59.057567+00', '2026-12-30 23:40:59.057567+00'),
	('84bd6248-b587-4f20-b3d8-6249daa752db', 'docker-public', 'docker', 'GROUP', true, 'docker-public', '{"group": {"memberNames": ["docker-hosted", "docker-hub-proxy"]}}', '2026-12-30 23:40:59.059654+00', '2026-12-30 23:40:59.059654+00'),
	('fa502d8b-3408-4137-933f-81d67e3c7d4e', 'team-files', 'raw', 'HOSTED', true, 'team', '{"storage": {"writePolicy": "ALLOW"}}', '2026-12-30 23:41:03.851564+00', '2026-12-30 23:41:03.851564+00'),
	('14f1f495-d52d-4ccb-961d-a7d636b04fa8', 'team-releases', 'maven2', 'HOSTED', true, 'team', '{"storage": {"writePolicy": "ALLOW_ONCE"}}', '2026-12-30 23:41:03.866709+00', '2026-12-30 23:41:03.866709+00'),
	('8c249ad9-8a77-4849-b521-c706ff3eee25', 'guarded', 'maven2', 'PROXY', true, 'team', '{"proxy": {"remoteUrl": "https://repo1.maven.org/maven2/"}}', '2026-12-30 23:41:03.990534+00', '2026-12-30 23:41:03.990534+00'),
	('fd02fdd4-893f-46c4-9e9c-e7d42c400ac4', 'team-maven', 'maven2', 'GROUP', true, 'team', '{"group": {"memberNames": ["team-releases", "maven-central"]}}', '2026-12-30 23:41:04.015693+00', '2026-12-30 23:41:04.015693+00'),
	('d214ed53-af8a-41c1-8ef5-701ae952a31c', 'partner', 'maven2', 'PROXY', true, 'team', '{"proxy": {"password": "upgrade-test-upstream", "username": "upgrade-test", "remoteUrl": "https://repo1.maven.org/maven2/", "routingRule": "no-internal"}}', '2026-12-30 23:41:03.968836+00', '2026-12-30 23:41:06.838452+00');


--
-- Data for Name: repository_cleanup_policies; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.repository_cleanup_policies VALUES
	('fa502d8b-3408-4137-933f-81d67e3c7d4e', 'unused-files');


--
-- Data for Name: repository_permission_settings; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.repository_permission_settings VALUES
	(1, true, '2026-12-30 23:41:06.808544+00', 'admin');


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
	('nx-admin', 'nx-admin', 'Administrator Role', 'default', true, '2026-12-30 23:40:34.283658+00', '2026-12-30 23:40:34.283658+00'),
	('nx-anonymous', 'nx-anonymous', 'Anonymous Role', 'default', true, '2026-12-30 23:40:34.283658+00', '2026-12-30 23:40:34.283658+00'),
	('nx-viewer', 'nx-viewer', 'Read-only viewer role (default for LDAP users)', 'default', true, '2026-12-30 23:40:34.491961+00', '2026-12-30 23:40:34.491961+00'),
	('nx-publisher', 'nx-publisher', 'Read, publish and replace artifacts in all repositories, for example for CI', 'default', true, '2026-12-30 23:40:35.082264+00', '2026-12-30 23:40:35.082264+00'),
	('nx-repository-manager', 'nx-repository-manager', 'Create, change and delete repositories, and read them', 'default', true, '2026-12-30 23:40:35.082264+00', '2026-12-30 23:40:35.082264+00'),
	('team-deployer', 'Team deployer', 'May publish', 'default', false, '2026-12-30 23:41:02.837595+00', '2026-12-30 23:41:02.837595+00');


--
-- Data for Name: routing_rules; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.routing_rules VALUES
	('no-internal', 'Upgrade test', 'BLOCK', '{"patterns": ["^/com/example/.*"]}', '2026-12-30 23:41:06.697935+00');


--
-- Data for Name: scheduled_tasks; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.scheduled_tasks VALUES
	('a9a95cfd-cc75-4213-8f9a-b3f6d2fc8bb9', 'Advisory sync (repository firewall)', 'security.advisory.sync', '0 30 2 * * ?', '{}', true, 'WAITING', NULL, NULL, '2026-12-31 00:40:34.813614+00', NULL, '2026-12-30 23:40:34.813614+00', NULL, NULL),
	('9b245699-1264-4ec3-b46c-daf4e0f39007', 'Firewall quarantine re-evaluation', 'security.firewall.quarantine.reevaluate', '0 */15 * * * ?', '{}', true, 'WAITING', NULL, NULL, '2026-12-30 23:55:34.877981+00', NULL, '2026-12-30 23:40:34.877981+00', NULL, NULL),
	('e4fc99e3-f4ee-42de-b837-91ceb6ce9a75', 'Firewall exemption expiry', 'security.firewall.exemption.expiry', '0 0 6 * * ?', '{}', true, 'WAITING', NULL, NULL, '2026-12-31 01:40:34.877981+00', NULL, '2026-12-30 23:40:34.877981+00', NULL, NULL),
	('dea36882-24d9-4f95-9375-d429defda301', 'Firewall component facts resolution', 'security.firewall.facts.resolve', '0 3/10 * * * ?', '{}', true, 'WAITING', NULL, NULL, '2026-12-31 00:00:34.877981+00', NULL, '2026-12-30 23:40:34.877981+00', NULL, NULL),
	('14bd38c5-6a50-40dc-abbd-a8a0f517b4bd', 'Purge old audit log entries', 'audit.purge', '0 0 4 * * ?', '{}', true, 'WAITING', NULL, NULL, '2026-12-31 23:40:35.074214+00', NULL, '2026-12-30 23:40:35.074214+00', NULL, NULL),
	('8680113a-9d70-4799-88fd-2914ff6a9671', 'Check blob stores', 'blobstore.check', '0 0 5 ? * SUN', '{}', true, 'WAITING', NULL, NULL, '2026-12-31 00:40:35.103525+00', NULL, '2026-12-30 23:40:35.103525+00', NULL, NULL),
	('398ac13b-5bcd-4a5a-ba86-f2fd970e7c1a', 'Cleanup repositories', 'repository.cleanup', '0 0 1 * * ?', '{}', true, 'WAITING', NULL, NULL, '2026-12-31 01:00:00+00', NULL, '2026-12-30 23:40:34.283658+00', NULL, NULL),
	('3ca88190-9745-449f-bea5-1d43a5d5cb62', 'Compact blob store', 'blobstore.compact', '0 0 2 * * ?', '{"blobStoreName": "default"}', true, 'WAITING', NULL, NULL, '2026-12-31 02:00:00+00', NULL, '2026-12-30 23:40:34.283658+00', NULL, NULL),
	('6ab14484-0154-4af7-98f5-f272ad92deed', 'Purge negative cache', 'proxy.negative-cache.purge', '0 */15 * * * ?', '{}', true, 'WAITING', NULL, NULL, '2026-12-30 23:45:00+00', NULL, '2026-12-30 23:40:34.283658+00', NULL, NULL),
	('ed3b0aee-2553-42d9-a391-4532a8d3c326', 'NVD firewall sync', 'security.nvd.sync', '0 0 3 * * ?', '{}', true, 'WAITING', NULL, NULL, '2026-12-31 03:00:00+00', NULL, '2026-12-30 23:40:34.498085+00', NULL, NULL);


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
	('anonymous', 'Anonymous', 'User', 'anonymous@example.com', '!no-password', 'ACTIVE', 'default', '2026-12-30 23:40:34.283658+00', '2026-12-30 23:40:34.89434+00', NULL),
	('admin', 'Administrator', '', 'admin@example.com', '$2a$10$Enam0P0ycRJa01zFusP4NOFsspnWcN9kCEC8u046WUi3l6T7Vk.0q', 'ACTIVE', 'default', '2026-12-30 23:40:34.283658+00', '2026-12-30 23:41:02.245186+00', 'fd519953-aa2c-477b-bcf1-dd9dea2c2fbd'),
	('deployer', 'Upgrade', 'Test', 'deployer@example.com', '$2a$10$wc1eL85ExOa.IIVlqrhjj.eiilio4yz24ovmw1uhn7DE3aNwiD65m', 'ACTIVE', 'default', '2026-12-30 23:41:03.337982+00', '2026-12-30 23:41:03.337982+00', '5cb167df-4d89-4107-ac3a-7995612bcc2d'),
	('former-colleague', 'Upgrade', 'Test', 'former-colleague@example.com', '$2a$10$PC/gvlaVa.l5xk9xV/aH.eWGvwTDbTdMvSUFNFLHAA0m6wbJL3AG6', 'DISABLED', 'default', '2026-12-30 23:41:03.765611+00', '2026-12-30 23:41:03.790949+00', '1e0c4b96-1c7c-4677-8997-4f91088ab4c6');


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


