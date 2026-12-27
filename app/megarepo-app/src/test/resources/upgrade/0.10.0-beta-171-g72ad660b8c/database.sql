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
    created_at timestamp with time zone DEFAULT now() NOT NULL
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
    created_at timestamp with time zone DEFAULT now() NOT NULL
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
    updated_at timestamp with time zone DEFAULT now() NOT NULL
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
	('2b29e400-c565-4fc0-97e8-e36408c31070', 'a36963b4-698c-4394-9e63-dc27e47a2fb8', 'd4213765-b097-49a6-9809-cfc85cf6a933', 'nuget', 'v3-flatcontainer/upgrade.library/1.0.0/upgrade.library.nuspec', 'nuget-hosted@vol-00/chap-001/c6d13bfe-d58b-47b1-8eab-077232904360', 'application/xml', 245, '219bf8c11e30a5fd502e91cf78417d7c', 'b2f88df20b0dc40a5439fcc2f027690b3272218a', '282f09924e085752f5e50f932c3999bad88cd212b01f42c27dd6a8e0b061a2ca', 'c2203b2593299a725a1a5ae9009e4e6c7756d897a2d21e5e058bc7dec4e5c91b950ded97578771e4af8bd7f4b6221c6ecd486a43a5db54e18bfa0254033ce5d7', false, NULL, '2026-12-27 13:27:54.763104+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 13:27:54.763104+00', '2026-12-27 13:27:54.763104+00'),
	('4c0e4145-1d29-496f-8538-88284c40e426', '76089dba-a0ac-418f-a2c6-613174ebbeec', '8438292d-cd8d-42b7-88d4-fb1018aac20b', 'maven2', 'com/example/upgrade/library/1.0.0/library-1.0.0.pom', 'maven-releases@vol-00/chap-001/fa72e0ac-f69d-4feb-acba-331a153c19e9', 'application/xml', 189, '72255956eda78fe9aecafac55f6db8ab', '8ef02caffdffba9327f45d2c486e1de0b4f97a4c', '518d3cdd9315154a5afd78343ffcda000d74d175bff7dc4a348f1bc99bd85f96', '8a0f2086aa8e364db2057e5c67e9c7a0b35d39fe40e372ad28b63ba6d98c13bf05034bf89789027168a4a9bdb583ea327d430b190e682813380166074cd08d54', false, '2026-12-27 13:28:04.391096+00', '2026-12-27 13:27:53.651061+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 13:27:53.651061+00', '2026-12-27 13:27:53.651061+00'),
	('aa2270c2-1696-47c9-9f4f-61d5b6c58ade', 'cf5184ac-7117-4f27-bd1b-2062bfd10f4b', '24643157-4438-4efd-8e3d-9d30d1eb31d6', 'maven2', 'com/example/upgrade/library/1.1.0-SNAPSHOT/library-1.1.0-20260101.120000-1.jar', 'maven-snapshots@vol-00/chap-000/c34438ea-94d7-40e3-aa4f-d211f8be2c01', 'application/octet-stream', 275, 'c29398874c3417c02086ecabf1b51e36', 'b8f08b534232f68213d4a3b14fc3f6497763aab1', 'ac3f6aee59b1869baf025e77302302aaa803c8db27ca34e8f685933618bcff3d', '71a13f50ad2bb0eb2fa4747a8ce8cac3e5e379437c3ba38630403eac2b2567902172da349a468aa5e4bd1284dc2b4d976f15af18e308585b39a5117ccab93e8d', false, '2026-12-27 13:28:04.475205+00', '2026-12-27 13:27:53.734384+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 13:27:53.734384+00', '2026-12-27 13:27:53.734384+00'),
	('7552ca25-8be7-47da-9554-509bf99936b5', 'cf5184ac-7117-4f27-bd1b-2062bfd10f4b', '24643157-4438-4efd-8e3d-9d30d1eb31d6', 'maven2', 'com/example/upgrade/library/1.1.0-SNAPSHOT/library-1.1.0-20260101.120000-1.pom', 'maven-snapshots@vol-00/chap-001/63f20173-6925-44a1-acf2-68337d9d81a2', 'application/xml', 198, '2dbbe998b4d8f86b97e185513495a6ed', '6d9ebc9945db26667eb55f38a542931d8b9dffe6', 'cbe2cb98fdcb4bfb2b8429db85688dcaf3c27db64f3d31722027595386889655', 'cc13cb4d01a2e2e9535f73c17f4906dc3fa255e25806f31ba309721685ab7f7285c38a36736b57c285a5d9d37a06cd99237c8644a8a463e034cd2df44de9081f', false, '2026-12-27 13:28:04.614098+00', '2026-12-27 13:27:53.813171+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 13:27:53.813171+00', '2026-12-27 13:27:53.813171+00'),
	('aa86b950-1aef-4629-83b0-2ccb7d4fe61e', '1ffee514-2c61-4185-bd66-d223f77cb2e8', '8f6f4b95-8601-4b28-b551-706acc0c3125', 'maven2', 'com/example/upgrade/library/2.0.0/library-2.0.0.pom', 'team@vol-00/chap-001/2da6e343-65bc-4ec4-8760-b6022ee3a9e3', 'application/xml', 189, '7fc583362bdd7d83e2f4ff097c3a8305', 'dc7a950a26d2b7daf49d6ae0ec375a35f0c5500f', '0318f77664761d84144bd9445518e8ed414dda22ff655a48b55f768718b3a5a0', '4d767eb461e61684593f6e1c5c6bbe64b666ff251138bb5d8365c9400f8f83c9238e7b5c70298b97e389c495920f2d341f7e97f90b3efef93c177950a6707df9', false, '2026-12-27 13:28:04.838045+00', '2026-12-27 13:27:53.982902+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 13:27:53.982902+00', '2026-12-27 13:27:53.982902+00'),
	('020434f1-65fa-48a0-b376-9d934955f9fe', '1ffee514-2c61-4185-bd66-d223f77cb2e8', '8f6f4b95-8601-4b28-b551-706acc0c3125', 'maven2', 'com/example/upgrade/library/2.0.0/library-2.0.0.jar', 'team@vol-00/chap-000/49e563e7-cd82-4a9b-a996-57cd3add06af', 'application/octet-stream', 266, 'acc37315fc8e18362ef116bafa60ec4e', '5ae8e2ebd4a46e753c55603da6957b143e3732bf', '0207e10831351a4832dd8e3ca832227453d868ba43481ddab2fd083d3583fc53', '180000ec6f6d035b40c821547ad52e9f2d516bc9329181c39b5dcb929bd6a6214c1e114ae7871170cf9f83b0e97c615d7b5e0b7641c69174949680de27c9a09c', false, '2026-12-27 13:28:04.92815+00', '2026-12-27 13:27:53.893881+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 13:27:53.893881+00', '2026-12-27 13:27:53.893881+00'),
	('bc37bb95-4d0f-42ae-8189-fc68dca40330', 'dcfadc16-cd4e-4dc2-a7ef-2807bc1e9cc3', 'eab95fc8-797c-475f-89ba-f8784c6a1c38', 'npm', '-/upgrade-library-1.0.0.tgz', 'npm-hosted@vol-00/chap-000/d358c1ee-7759-4e72-bcae-ea19d3c1247e', 'application/gzip', 206, '999f60fa27bbf9248451b316446bcc89', '36cf28e1824f8e359b0791f11dc42a36b0761a32', 'ae08104f95d1da1197d1d6b5de4b465b24a04a538cf522a0e39f827db83c902c', 'adeb6e85788b1a0fe86b987c7c3093b37e3336ac75d7043de3102afbccae56c2100cf71fec968dbc5a186cd2012178f0478f6aa88915b684d5bccdb2c9ae1007', false, '2026-12-27 13:28:05.008343+00', '2026-12-27 13:27:54.081757+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 13:27:54.081757+00', '2026-12-27 13:27:54.081757+00'),
	('545d2ca4-0c5d-4bf7-866a-8731ae39341d', 'dcfadc16-cd4e-4dc2-a7ef-2807bc1e9cc3', '7c0ca8e3-1f48-4e2e-b547-def437691771', 'npm', '-/upgrade-library-1.1.0.tgz', 'npm-hosted@vol-00/chap-001/832a62e5-72c6-4025-8401-d0914834290b', 'application/gzip', 206, '4520c723ba79d0f771bab2d301541755', 'faa95dc6182444b6bdb8a12794969586d4365d98', 'cff1838929ddc5a5e3b0387f668ccbeb1203ad2a69788ab2a5ad83e37ee05d48', '2bcc9f2f7285be942dfa48c70744a86f5cf35920f0c14019e4b39a487d608c8334394f431153d44c6954484390405803aef89cce2db64abcd90717d2bd90ea8c', false, '2026-12-27 13:28:05.083864+00', '2026-12-27 13:27:54.25488+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 13:27:54.25488+00', '2026-12-27 13:27:54.25488+00'),
	('d974996f-fbaf-4a11-94d8-2901e7de6569', 'dcfadc16-cd4e-4dc2-a7ef-2807bc1e9cc3', 'f4fc65ae-2855-4a97-8963-f2d3ba2120bb', 'npm', '@upgrade/scoped/-/scoped-1.0.0.tgz', 'npm-hosted@vol-00/chap-002/452f1df9-7eff-48a2-9b01-cba7a28f121d', 'application/gzip', 206, 'aee56f10560fb9291b25a87c9e571183', 'a5bf0e4a9164e55ebafb889ef848279005aa126b', 'c00989bc14df5332bec0127de6623b6c70f579fa29ef05286cc36affb243e6eb', 'bc379ad4a31985207cd400718711e602f4b2525a1dce29221bd1ebaa1731d8a97a18efcef329edbac37a3c371aa843d1e109266d882f2797b4aac54249a4f810', false, '2026-12-27 13:28:05.159003+00', '2026-12-27 13:27:54.420159+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 13:27:54.420159+00', '2026-12-27 13:27:54.420159+00'),
	('43ad5c74-7018-446a-91ee-86f82aa224fa', '0cab8b5e-835c-4fcc-834f-46298058a81b', '1368ed55-ac2e-45d1-98d5-1537f3bf024e', 'pypi', 'packages/upgrade_library-1.0.0-py3-none-any.whl', 'pypi-hosted@vol-00/chap-000/909afc6a-5b43-4802-bfef-09240b76ecc5', 'application/octet-stream', 367, 'bbca5a4e3b571e4f5591003cbe4af6a5', 'bf2675ddd6fb282a519d433cf2aca506f68f2304', 'c94d409dd1798f1f56418239152657d8a51036651c0830eae0c044e90eaa1f2f', '3d5526860cd2742afac5fd0cc49a301d9d8a098be4da979b93ea121e3d6969ba99c5a1161da232e867816c6a8a7c9dbde9f3588fa856b43d9b9a483bb55a64e4', false, '2026-12-27 13:28:05.233929+00', '2026-12-27 13:27:54.662124+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 13:27:54.662124+00', '2026-12-27 13:27:54.662124+00'),
	('c6df8250-80da-421b-b761-63d0c220628c', 'a36963b4-698c-4394-9e63-dc27e47a2fb8', 'd4213765-b097-49a6-9809-cfc85cf6a933', 'nuget', 'v3-flatcontainer/upgrade.library/1.0.0/upgrade.library.1.0.0.nupkg', 'nuget-hosted@vol-00/chap-000/f8deb43a-8130-4d9c-8b1e-dc20be395b86', 'application/zip', 507, 'e980e1b83e2815b14b62e86a9755e6f4', '9c38fc95add2f835c7d5d5f2b16dda072ae6ca45', '7bdb1f2754d03884c6340287b3430040ed1a0c7ef4242456bf13dfd7765445d1', '546d1e30d6340947c5a869c133c10d07151e100cb3426142295f02c31f2a7a1eed74fccd4dbddb06d1085e272cfc48dad3165649312e8cddf104e38758483102', false, '2026-12-27 13:28:05.307575+00', '2026-12-27 13:27:54.759895+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 13:27:54.759895+00', '2026-12-27 13:27:54.759895+00'),
	('41bdc671-1f7f-431f-ad40-0965d60578ba', '16734896-72c9-496f-84dd-bb213c1c71de', '4f75918b-8631-4c06-881f-935641e4768d', 'raw', 'docs/every-byte.bin', 'team@vol-00/chap-002/e0588aa4-8de0-4db9-9a7f-1dfd9bd831ec', 'application/octet-stream', 256, 'e2c865db4162bed963bfaa9ef6ac18f0', '4916d6bdb7f78e6803698cab32d1586ea457dfc8', '40aff2e9d2d8922e47afd4648e6967497158785fbd1da870e7110266bf944880', '1e7b80bc8edc552c8feeb2780e111477e5bc70465fac1a77b29b35980c3f0ce4a036a6c9462036824bd56801e62af7e9feba5c22ed8a5af877bf7de117dcac6d', false, '2026-12-27 13:28:05.383401+00', '2026-12-27 13:27:54.843118+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 13:27:54.843118+00', '2026-12-27 13:27:54.843118+00'),
	('422e9608-2b93-43fb-a825-050e68656d4a', 'f8b7685e-7744-4943-97ca-20c96f792bf8', '9cbc0ff3-83c1-460a-b681-207b1844dfc6', 'raw', 'hello.txt', 'raw-hosted@vol-00/chap-000/c0a97386-45f5-4bb0-8790-eba9a1e73199', 'text/plain', 30, '1f2fde9fa86c855915c5d5635bb4f1d7', 'e53a400df6b92b2813aed3f47560803cb253b12e', '958c0c961c4931801379eb9f4b0b6a2ea8ca0a1a9949d1ab210854d732910e55', '532981ccc142be732502929ad55aedc117471105c7775f1566b2fb0493574c9924cd4831699dfa3de1dc22ffb61bc8b2f9b81fd40931a27ebad30143e5d91bd2', false, '2026-12-27 13:28:05.453847+00', '2026-12-27 13:27:54.921297+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 13:27:54.921297+00', '2026-12-27 13:27:54.921297+00'),
	('609c3222-4b55-438a-b506-cb6c9a483da1', 'd9bba3a4-7acc-4672-8d86-b3a3f5ce4b9e', NULL, 'docker', 'v2/team/app/blobs/sha256:519bbf4427ce65cd05f107f39ad9b781e44ef756339f8343303f898f41e110d0', 'docker-hosted@vol-00/chap-000/d14717ba-da69-441f-bea8-633821f10949', 'application/octet-stream', 86, NULL, NULL, '519bbf4427ce65cd05f107f39ad9b781e44ef756339f8343303f898f41e110d0', NULL, false, NULL, '2026-12-27 13:27:55.072694+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 13:27:55.072694+00', '2026-12-27 13:27:55.072694+00'),
	('043aa3d4-8dfe-45e4-9579-e63192be2fbf', 'd9bba3a4-7acc-4672-8d86-b3a3f5ce4b9e', NULL, 'docker', 'v2/team/app/blobs/sha256:19d366f3aecf5db55a3b712cd9cd5f0524ef9e8b7762117d5cceb17f09076a7e', 'docker-hosted@vol-00/chap-001/74fee12f-9a1b-42b8-9392-59f857cacc50', 'application/octet-stream', 108, NULL, NULL, '19d366f3aecf5db55a3b712cd9cd5f0524ef9e8b7762117d5cceb17f09076a7e', NULL, false, NULL, '2026-12-27 13:27:55.233626+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 13:27:55.233626+00', '2026-12-27 13:27:55.233626+00'),
	('68e312f8-0798-4b76-85f9-1412d33c2a02', 'd9bba3a4-7acc-4672-8d86-b3a3f5ce4b9e', NULL, 'docker', 'v2/team/app/manifests/sha256:79759742431ac4279d88a582247d3410821e8f516f14649190831f4e8fa70ba9', 'docker-hosted@vol-00/chap-002/6d804204-92a3-4258-a607-f9d6d7aa45b9', 'application/vnd.docker.distribution.manifest.v2+json', 439, NULL, NULL, '79759742431ac4279d88a582247d3410821e8f516f14649190831f4e8fa70ba9', NULL, false, NULL, '2026-12-27 13:27:55.315568+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 13:27:55.315568+00', '2026-12-27 13:27:55.315568+00'),
	('52bf5aa8-8a86-44b3-93f8-14b75fa258ce', '76089dba-a0ac-418f-a2c6-613174ebbeec', '8438292d-cd8d-42b7-88d4-fb1018aac20b', 'maven2', 'com/example/upgrade/library/1.0.0/library-1.0.0.jar', 'maven-releases@vol-00/chap-000/2fd03b89-1075-4df7-bdeb-267ba9908599', 'application/octet-stream', 266, '530541ffe033805c3e735cbc1970d1e9', 'd203f39514bdb332e382e4b508ed59a2387cddb7', 'b7b6060b3b801e0130da7d4b19aa79ffc07f34156f34e81b2b97d68c26a9e19d', '7697c8d9eb7f8f929e17d3e393d527683ada7c83ced367c88b8efc10f41551898a60f8c5cf101f49c0b43752bc60471d9ece7d9b156b417340d25d16b93c1cd7', false, '2026-12-27 13:28:04.314138+00', '2026-12-27 13:27:53.552898+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 13:27:53.552898+00', '2026-12-27 13:27:53.552898+00'),
	('fb40a0b2-f42e-4e8a-9ba9-f1526b6b9182', 'd9bba3a4-7acc-4672-8d86-b3a3f5ce4b9e', NULL, 'docker', 'v2/team/app/manifests/1.0', 'docker-hosted@vol-00/chap-002/6d804204-92a3-4258-a607-f9d6d7aa45b9', 'application/vnd.docker.distribution.manifest.v2+json', 439, NULL, NULL, '79759742431ac4279d88a582247d3410821e8f516f14649190831f4e8fa70ba9', NULL, false, '2026-12-27 13:28:05.674892+00', '2026-12-27 13:27:55.315568+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 13:27:55.315568+00', '2026-12-27 13:27:55.315568+00'),
	('b6b00a91-728c-4888-add9-b623024f3a59', '48b0481d-27c0-497a-96b8-ab291a6df520', '6e3dd983-c1b1-42e8-a068-69da54325c5b', 'maven2', 'aopalliance/aopalliance/1.0/aopalliance-1.0.jar', 'maven-central@vol-00/chap-000/e88e139d-5da6-4031-a598-c81251d16ab9', 'application/java-archive', 4467, '04177054e180d09e3998808efa0401c7', '0235ba8b489512805ac13a8f9ea77a1ca5ebe3e8', '0addec670fedcd3f113c5c8091d783280d23f75e3acb841b61a9cdb079376a08', '3f44a932d8c00cfeee2eb057bcd7c301a2d029063e0a916e1e20b3aec4877d19d67a2fd8aaf58fa2d5a00133d1602128a7f50912ffb6cabc7b0fdc7fbda3f8a1', false, '2026-12-27 13:28:05.748848+00', '2026-12-27 13:27:55.649044+00', 'proxy', NULL, '{}', '2026-12-27 13:27:55.649044+00', '2026-12-27 13:27:55.649044+00'),
	('eb311f23-4bc2-47ba-a3d0-da3d3cc1ae12', 'bc254023-ca28-4d73-b8a6-51ce99f8b0e3', '3df19d52-1064-4266-b4ce-a5dd624e8967', 'maven2', 'aopalliance/aopalliance/1.0/aopalliance-1.0.jar', 'team@vol-00/chap-003/40ae68df-910a-4c5d-aeca-68d679e7e5d4', 'application/java-archive', 4467, '04177054e180d09e3998808efa0401c7', '0235ba8b489512805ac13a8f9ea77a1ca5ebe3e8', '0addec670fedcd3f113c5c8091d783280d23f75e3acb841b61a9cdb079376a08', '3f44a932d8c00cfeee2eb057bcd7c301a2d029063e0a916e1e20b3aec4877d19d67a2fd8aaf58fa2d5a00133d1602128a7f50912ffb6cabc7b0fdc7fbda3f8a1', false, '2026-12-27 13:28:05.824699+00', '2026-12-27 13:27:55.782126+00', 'proxy', NULL, '{}', '2026-12-27 13:27:55.782126+00', '2026-12-27 13:27:55.782126+00'),
	('d3f6967f-ce9d-45a8-9cde-e534698f8ebe', 'f620cf41-62e0-4fbf-b47f-8b0f8a825ad5', '2b3f757e-9118-48ee-a8f3-c1c7643583e7', 'maven2', 'aopalliance/aopalliance/1.0/aopalliance-1.0.pom', 'team@vol-00/chap-004/663c5aa8-3303-4394-9b5b-072a663a87cb', 'text/xml', 363, '9888dc04fe79d5afcf43e2697691fff9', '5128a2b0efbba460a1178d07773618e0986ea152', '26e82330157d6b844b67a8064945e206581e772977183e3e31fec6058aa9a59b', 'e15970e4dfe9a5df2d105a5f220f9950b0932e3e3d50534098e21ba2a602da375ecc17e5c0e54af8cf120da50c9148e749ed87e5153353b53bf92f8fced47425', false, '2026-12-27 13:28:05.896049+00', '2026-12-27 13:27:56.450575+00', 'proxy', NULL, '{}', '2026-12-27 13:27:56.450575+00', '2026-12-27 13:27:56.450575+00');


--
-- Data for Name: audit_log; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.audit_log VALUES
	(1, '2026-12-27 13:27:53.562268+00', 'deployer', 'UPLOAD', 'maven-releases', 'com/example/upgrade/library/1.0.0/library-1.0.0.jar', NULL, 266, '127.0.0.1', 'maven2', NULL),
	(2, '2026-12-27 13:27:53.654309+00', 'deployer', 'UPLOAD', 'maven-releases', 'com/example/upgrade/library/1.0.0/library-1.0.0.pom', NULL, 189, '127.0.0.1', 'maven2', NULL),
	(3, '2026-12-27 13:27:53.737024+00', 'deployer', 'UPLOAD', 'maven-snapshots', 'com/example/upgrade/library/1.1.0-SNAPSHOT/library-1.1.0-20260101.120000-1.jar', NULL, 275, '127.0.0.1', 'maven2', NULL),
	(4, '2026-12-27 13:27:53.816194+00', 'deployer', 'UPLOAD', 'maven-snapshots', 'com/example/upgrade/library/1.1.0-SNAPSHOT/library-1.1.0-20260101.120000-1.pom', NULL, 198, '127.0.0.1', 'maven2', NULL),
	(5, '2026-12-27 13:27:53.896792+00', 'deployer', 'UPLOAD', 'team-releases', 'com/example/upgrade/library/2.0.0/library-2.0.0.jar', NULL, 266, '127.0.0.1', 'maven2', NULL),
	(6, '2026-12-27 13:27:53.985787+00', 'deployer', 'UPLOAD', 'team-releases', 'com/example/upgrade/library/2.0.0/library-2.0.0.pom', NULL, 189, '127.0.0.1', 'maven2', NULL),
	(7, '2026-12-27 13:27:54.086616+00', 'deployer', 'UPLOAD', 'npm-hosted', 'upgrade-library', NULL, 742, '127.0.0.1', 'npm', NULL),
	(8, '2026-12-27 13:27:54.171416+00', 'deployer', 'DOWNLOAD', 'npm-hosted', 'upgrade-library', NULL, 549, '127.0.0.1', 'npm', 12),
	(9, '2026-12-27 13:27:54.25766+00', 'deployer', 'UPLOAD', 'npm-hosted', 'upgrade-library', NULL, 742, '127.0.0.1', 'npm', NULL),
	(10, '2026-12-27 13:27:54.334944+00', 'deployer', 'DOWNLOAD', 'npm-hosted', 'upgrade-library', NULL, 982, '127.0.0.1', 'npm', 5),
	(11, '2026-12-27 13:27:54.422512+00', 'deployer', 'UPLOAD', 'npm-hosted', '@upgrade/scoped', NULL, 726, '127.0.0.1', 'npm', NULL),
	(12, '2026-12-27 13:27:54.495129+00', 'deployer', 'DOWNLOAD', 'npm-hosted', '@upgrade/scoped', NULL, 556, '127.0.0.1', 'npm', 6),
	(13, '2026-12-27 13:27:54.665017+00', 'deployer', 'UPLOAD', 'pypi-hosted', '', NULL, 910, '127.0.0.1', 'pypi', NULL),
	(14, '2026-12-27 13:27:54.765951+00', 'deployer', 'UPLOAD', 'nuget-hosted', 'api/v2/package', NULL, 677, '127.0.0.1', 'nuget', NULL),
	(15, '2026-12-27 13:27:54.845717+00', 'deployer', 'UPLOAD', 'team-files', 'docs/every-byte.bin', NULL, 256, '127.0.0.1', 'raw', NULL),
	(16, '2026-12-27 13:27:54.924313+00', 'deployer', 'UPLOAD', 'raw-hosted', 'hello.txt', NULL, 30, '127.0.0.1', 'raw', NULL),
	(17, '2026-12-27 13:27:55.000089+00', 'deployer', 'UPLOAD', 'docker-hosted', 'v2/team/app/blobs/uploads', NULL, 0, '127.0.0.1', 'docker', NULL),
	(18, '2026-12-27 13:27:55.076001+00', 'deployer', 'UPLOAD', 'docker-hosted', 'v2/team/app/blobs/uploads/9d2d4f02-da26-4e8d-98b9-368444408603', NULL, 86, '127.0.0.1', 'docker', NULL),
	(19, '2026-12-27 13:27:55.145528+00', 'deployer', 'UPLOAD', 'docker-hosted', 'v2/team/app/blobs/uploads', NULL, 0, '127.0.0.1', 'docker', NULL),
	(20, '2026-12-27 13:27:55.236445+00', 'deployer', 'UPLOAD', 'docker-hosted', 'v2/team/app/blobs/uploads/fe81df7a-abab-420e-9f93-f12c6363b601', NULL, 108, '127.0.0.1', 'docker', NULL),
	(21, '2026-12-27 13:27:55.323506+00', 'deployer', 'UPLOAD', 'docker-hosted', 'v2/team/app/manifests/1.0', NULL, 439, '127.0.0.1', 'docker', NULL),
	(22, '2026-12-27 13:27:55.652392+00', 'deployer', 'PROXY_FETCH', 'maven-central', 'aopalliance/aopalliance/1.0/aopalliance-1.0.jar', 'https://repo1.maven.org/maven2/aopalliance/aopalliance/1.0/aopalliance-1.0.jar', 4467, '127.0.0.1', 'maven2', 13),
	(23, '2026-12-27 13:27:55.655967+00', 'deployer', 'DOWNLOAD', 'maven-central', 'aopalliance/aopalliance/1.0/aopalliance-1.0.jar', NULL, 4467, '127.0.0.1', 'maven2', 259),
	(24, '2026-12-27 13:27:55.784695+00', 'deployer', 'PROXY_FETCH', 'partner', 'aopalliance/aopalliance/1.0/aopalliance-1.0.jar', 'https://repo1.maven.org/maven2/aopalliance/aopalliance/1.0/aopalliance-1.0.jar', 4467, '127.0.0.1', 'maven2', 8),
	(25, '2026-12-27 13:27:55.787348+00', 'deployer', 'DOWNLOAD', 'partner', 'aopalliance/aopalliance/1.0/aopalliance-1.0.jar', NULL, 4467, '127.0.0.1', 'maven2', 62),
	(26, '2026-12-27 13:27:56.453212+00', 'admin', 'PROXY_FETCH', 'guarded', 'aopalliance/aopalliance/1.0/aopalliance-1.0.pom', 'https://repo1.maven.org/maven2/aopalliance/aopalliance/1.0/aopalliance-1.0.pom', 363, '127.0.0.1', 'maven2', 7),
	(27, '2026-12-27 13:28:04.317977+00', 'admin', 'DOWNLOAD', 'maven-releases', 'com/example/upgrade/library/1.0.0/library-1.0.0.jar', NULL, 266, '127.0.0.1', 'maven2', 8),
	(28, '2026-12-27 13:28:04.395428+00', 'admin', 'DOWNLOAD', 'maven-releases', 'com/example/upgrade/library/1.0.0/library-1.0.0.pom', NULL, 189, '127.0.0.1', 'maven2', 6),
	(29, '2026-12-27 13:28:04.518199+00', 'admin', 'DOWNLOAD', 'maven-snapshots', 'com/example/upgrade/library/1.1.0-SNAPSHOT/library-1.1.0-20260101.120000-1.jar', NULL, 275, '127.0.0.1', 'maven2', 52),
	(30, '2026-12-27 13:28:04.666074+00', 'admin', 'DOWNLOAD', 'maven-snapshots', 'com/example/upgrade/library/1.1.0-SNAPSHOT/library-1.1.0-20260101.120000-1.pom', NULL, 198, '127.0.0.1', 'maven2', 57),
	(31, '2026-12-27 13:28:04.753371+00', 'admin', 'DOWNLOAD', 'team-releases', 'com/example/upgrade/library/2.0.0/library-2.0.0.jar', NULL, 266, '127.0.0.1', 'maven2', 9),
	(32, '2026-12-27 13:28:04.842996+00', 'admin', 'DOWNLOAD', 'team-releases', 'com/example/upgrade/library/2.0.0/library-2.0.0.pom', NULL, 189, '127.0.0.1', 'maven2', 7),
	(33, '2026-12-27 13:28:04.931382+00', 'admin', 'DOWNLOAD', 'team-maven', 'com/example/upgrade/library/2.0.0/library-2.0.0.jar', NULL, 266, '127.0.0.1', 'maven2', 14),
	(34, '2026-12-27 13:28:05.011854+00', 'admin', 'DOWNLOAD', 'npm-hosted', '-/upgrade-library-1.0.0.tgz', NULL, 206, '127.0.0.1', 'npm', 5),
	(35, '2026-12-27 13:28:05.08724+00', 'admin', 'DOWNLOAD', 'npm-hosted', '-/upgrade-library-1.1.0.tgz', NULL, 206, '127.0.0.1', 'npm', 5),
	(36, '2026-12-27 13:28:05.161707+00', 'admin', 'DOWNLOAD', 'npm-hosted', '@upgrade/scoped/-/scoped-1.0.0.tgz', NULL, 206, '127.0.0.1', 'npm', 3),
	(37, '2026-12-27 13:28:05.236597+00', 'admin', 'DOWNLOAD', 'pypi-hosted', 'packages/upgrade_library-1.0.0-py3-none-any.whl', NULL, 367, '127.0.0.1', 'pypi', 4),
	(38, '2026-12-27 13:28:05.310576+00', 'admin', 'DOWNLOAD', 'nuget-hosted', 'v3-flatcontainer/upgrade.library/1.0.0/upgrade.library.1.0.0.nupkg', NULL, 507, '127.0.0.1', 'nuget', 5),
	(39, '2026-12-27 13:28:05.386676+00', 'admin', 'DOWNLOAD', 'team-files', 'docs/every-byte.bin', NULL, 256, '127.0.0.1', 'raw', 5),
	(40, '2026-12-27 13:28:05.456216+00', 'admin', 'DOWNLOAD', 'raw-hosted', 'hello.txt', NULL, 30, '127.0.0.1', 'raw', 4),
	(41, '2026-12-27 13:28:05.529351+00', 'admin', 'DOWNLOAD', 'docker-hosted', 'v2/team/app/blobs/sha256:519bbf4427ce65cd05f107f39ad9b781e44ef756339f8343303f898f41e110d0', NULL, 86, '127.0.0.1', 'docker', 3),
	(42, '2026-12-27 13:28:05.603576+00', 'admin', 'DOWNLOAD', 'docker-hosted', 'v2/team/app/blobs/sha256:19d366f3aecf5db55a3b712cd9cd5f0524ef9e8b7762117d5cceb17f09076a7e', NULL, 108, '127.0.0.1', 'docker', 3),
	(43, '2026-12-27 13:28:05.679351+00', 'admin', 'DOWNLOAD', 'docker-hosted', 'v2/team/app/manifests/1.0', NULL, 439, '127.0.0.1', 'docker', 6),
	(44, '2026-12-27 13:28:05.753052+00', 'admin', 'DOWNLOAD', 'maven-central', 'aopalliance/aopalliance/1.0/aopalliance-1.0.jar', NULL, 4467, '127.0.0.1', 'maven2', 6),
	(45, '2026-12-27 13:28:05.827463+00', 'admin', 'DOWNLOAD', 'partner', 'aopalliance/aopalliance/1.0/aopalliance-1.0.jar', NULL, 4467, '127.0.0.1', 'maven2', 5);


--
-- Data for Name: blob_stores; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.blob_stores VALUES
	('default', 'file', '{"path": "data/blobs/default"}', 'STARTED', '2026-12-27 13:27:46.03069+00', '2026-12-27 13:27:46.03069+00'),
	('maven-releases', 'File', '{"path": "data/blobs/maven-releases"}', 'STARTED', '2026-12-27 13:27:50.8363+00', '2026-12-27 13:27:50.8363+00'),
	('maven-snapshots', 'File', '{"path": "data/blobs/maven-snapshots"}', 'STARTED', '2026-12-27 13:27:50.877375+00', '2026-12-27 13:27:50.877375+00'),
	('maven-central', 'File', '{"path": "data/blobs/maven-central"}', 'STARTED', '2026-12-27 13:27:50.906854+00', '2026-12-27 13:27:50.906854+00'),
	('maven-public', 'File', '{"path": "data/blobs/maven-public"}', 'STARTED', '2026-12-27 13:27:50.928036+00', '2026-12-27 13:27:50.928036+00'),
	('npm-hosted', 'File', '{"path": "data/blobs/npm-hosted"}', 'STARTED', '2026-12-27 13:27:51.068611+00', '2026-12-27 13:27:51.068611+00'),
	('npm-proxy', 'File', '{"path": "data/blobs/npm-proxy"}', 'STARTED', '2026-12-27 13:27:51.075999+00', '2026-12-27 13:27:51.075999+00'),
	('npm-public', 'File', '{"path": "data/blobs/npm-public"}', 'STARTED', '2026-12-27 13:27:51.092305+00', '2026-12-27 13:27:51.092305+00'),
	('pypi-hosted', 'File', '{"path": "data/blobs/pypi-hosted"}', 'STARTED', '2026-12-27 13:27:51.130102+00', '2026-12-27 13:27:51.130102+00'),
	('pypi-proxy', 'File', '{"path": "data/blobs/pypi-proxy"}', 'STARTED', '2026-12-27 13:27:51.136606+00', '2026-12-27 13:27:51.136606+00'),
	('pypi-public', 'File', '{"path": "data/blobs/pypi-public"}', 'STARTED', '2026-12-27 13:27:51.142798+00', '2026-12-27 13:27:51.142798+00'),
	('nuget-hosted', 'File', '{"path": "data/blobs/nuget-hosted"}', 'STARTED', '2026-12-27 13:27:51.154388+00', '2026-12-27 13:27:51.154388+00'),
	('nuget-proxy', 'File', '{"path": "data/blobs/nuget-proxy"}', 'STARTED', '2026-12-27 13:27:51.159355+00', '2026-12-27 13:27:51.159355+00'),
	('nuget-public', 'File', '{"path": "data/blobs/nuget-public"}', 'STARTED', '2026-12-27 13:27:51.163555+00', '2026-12-27 13:27:51.163555+00'),
	('raw-hosted', 'File', '{"path": "data/blobs/raw-hosted"}', 'STARTED', '2026-12-27 13:27:51.17288+00', '2026-12-27 13:27:51.17288+00'),
	('docker-hosted', 'File', '{"path": "data/blobs/docker-hosted"}', 'STARTED', '2026-12-27 13:27:51.17701+00', '2026-12-27 13:27:51.17701+00'),
	('docker-hub-proxy', 'File', '{"path": "data/blobs/docker-hub-proxy"}', 'STARTED', '2026-12-27 13:27:51.181692+00', '2026-12-27 13:27:51.181692+00'),
	('docker-public', 'File', '{"path": "data/blobs/docker-public"}', 'STARTED', '2026-12-27 13:27:51.186347+00', '2026-12-27 13:27:51.186347+00'),
	('team', 'File', '{"path": "data/blobs/team"}', 'STARTED', '2026-12-27 13:27:53.026811+00', '2026-12-27 13:27:53.026811+00');


--
-- Data for Name: cleanup_policies; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.cleanup_policies VALUES
	('old-snapshots', 'maven2', 'Upgrade test', '{"lastDownloadedDays": 30}', '2026-12-27 13:27:56.736356+00');


--
-- Data for Name: components; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.components VALUES
	('8438292d-cd8d-42b7-88d4-fb1018aac20b', '76089dba-a0ac-418f-a2c6-613174ebbeec', 'maven2', 'com.example.upgrade', 'library', '1.0.0', '{}', '2026-12-27 13:27:53.539977+00', '2026-12-27 13:27:53.539977+00'),
	('24643157-4438-4efd-8e3d-9d30d1eb31d6', 'cf5184ac-7117-4f27-bd1b-2062bfd10f4b', 'maven2', 'com.example.upgrade', 'library', '1.1.0-SNAPSHOT', '{}', '2026-12-27 13:27:53.729863+00', '2026-12-27 13:27:53.729863+00'),
	('8f6f4b95-8601-4b28-b551-706acc0c3125', '1ffee514-2c61-4185-bd66-d223f77cb2e8', 'maven2', 'com.example.upgrade', 'library', '2.0.0', '{}', '2026-12-27 13:27:53.887719+00', '2026-12-27 13:27:53.887719+00'),
	('eab95fc8-797c-475f-89ba-f8784c6a1c38', 'dcfadc16-cd4e-4dc2-a7ef-2807bc1e9cc3', 'npm', NULL, 'upgrade-library', '1.0.0', '{}', '2026-12-27 13:27:54.076352+00', '2026-12-27 13:27:54.078502+00'),
	('7c0ca8e3-1f48-4e2e-b547-def437691771', 'dcfadc16-cd4e-4dc2-a7ef-2807bc1e9cc3', 'npm', NULL, 'upgrade-library', '1.1.0', '{}', '2026-12-27 13:27:54.248931+00', '2026-12-27 13:27:54.252318+00'),
	('f4fc65ae-2855-4a97-8963-f2d3ba2120bb', 'dcfadc16-cd4e-4dc2-a7ef-2807bc1e9cc3', 'npm', '@upgrade', 'scoped', '1.0.0', '{}', '2026-12-27 13:27:54.416816+00', '2026-12-27 13:27:54.418247+00'),
	('1368ed55-ac2e-45d1-98d5-1537f3bf024e', '0cab8b5e-835c-4fcc-834f-46298058a81b', 'pypi', NULL, 'upgrade-library', '1.0.0', '{}', '2026-12-27 13:27:54.660083+00', '2026-12-27 13:27:54.660083+00'),
	('d4213765-b097-49a6-9809-cfc85cf6a933', 'a36963b4-698c-4394-9e63-dc27e47a2fb8', 'nuget', NULL, 'upgrade.library', '1.0.0', '{"authors": "upgrade-test", "originalId": "Upgrade.Library", "description": "Upgrade test", "dependencies": "[]", "originalVersion": "1.0.0"}', '2026-12-27 13:27:54.753432+00', '2026-12-27 13:27:54.756324+00'),
	('4f75918b-8631-4c06-881f-935641e4768d', '16734896-72c9-496f-84dd-bb213c1c71de', 'raw', 'docs', 'every-byte.bin', '1', '{}', '2026-12-27 13:27:54.839763+00', '2026-12-27 13:27:54.839763+00'),
	('9cbc0ff3-83c1-460a-b681-207b1844dfc6', 'f8b7685e-7744-4943-97ca-20c96f792bf8', 'raw', NULL, 'hello.txt', '1', '{}', '2026-12-27 13:27:54.91555+00', '2026-12-27 13:27:54.91555+00'),
	('0efbee30-d2dc-41c8-9f2d-068cc4fa6a64', 'd9bba3a4-7acc-4672-8d86-b3a3f5ce4b9e', 'docker', 'team', 'app', '1.0', '{}', '2026-12-27 13:27:55.321589+00', '2026-12-27 13:27:55.321589+00'),
	('6e3dd983-c1b1-42e8-a068-69da54325c5b', '48b0481d-27c0-497a-96b8-ab291a6df520', 'maven2', 'aopalliance', 'aopalliance', '1.0', '{}', '2026-12-27 13:27:55.647582+00', '2026-12-27 13:27:55.647582+00'),
	('3df19d52-1064-4266-b4ce-a5dd624e8967', 'bc254023-ca28-4d73-b8a6-51ce99f8b0e3', 'maven2', 'aopalliance', 'aopalliance', '1.0', '{}', '2026-12-27 13:27:55.780683+00', '2026-12-27 13:27:55.780683+00'),
	('2b3f757e-9118-48ee-a8f3-c1c7643583e7', 'f620cf41-62e0-4fbf-b47f-8b0f8a825ad5', 'maven2', 'aopalliance', 'aopalliance', '1.0', '{}', '2026-12-27 13:27:56.449034+00', '2026-12-27 13:27:56.449034+00');


--
-- Data for Name: cve_affected_products; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: cve_entries; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: firewall_component_facts; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.firewall_component_facts VALUES
	('pkg:maven/aopalliance/aopalliance@1.0', 'maven', 'UNKNOWN', NULL, '{}', NULL, NULL, NULL, 0, NULL, '2026-12-27 13:27:56.474397+00', '2026-12-27 13:27:56.474398+00');


--
-- Data for Name: firewall_enforcement_settings; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.firewall_enforcement_settings VALUES
	(1, true, true, '2026-12-27 13:27:56.314756+00', '2026-12-27 13:27:56.314757+00', 'admin');


--
-- Data for Name: firewall_exemption; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: firewall_policy; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.firewall_policy VALUES
	('6ffeb4ed-7bde-4ecd-9ec1-464c4d0832e5', 'Default', 'Blocks components with a critical advisory (CVSS >= 9.0) and components flagged as malicious. Applies to repositories in QUARANTINE mode while firewall enforcement is switched on.', true, '2026-12-27 13:27:46.257477+00', 'system'),
	('771e816e-a9fb-4145-9de2-cf74ac00c19e', 'Nothing unknown', 'Upgrade test', false, '2026-12-27 13:27:55.902429+00', 'admin');


--
-- Data for Name: firewall_policy_rule; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.firewall_policy_rule VALUES
	('8bdd7049-a5aa-4ae6-ab98-6e7fec7df463', '6ffeb4ed-7bde-4ecd-9ec1-464c4d0832e5', 'CVSS_THRESHOLD', 'BLOCK', '{"minScore": 9.0}', true),
	('28b1fcd7-b2b2-4cd1-8609-4e269fc852db', '6ffeb4ed-7bde-4ecd-9ec1-464c4d0832e5', 'KNOWN_MALICIOUS', 'BLOCK', '{}', true),
	('279ee963-9ac6-40fb-a2e4-5e68dee3aaeb', '771e816e-a9fb-4145-9de2-cf74ac00c19e', 'UNKNOWN_COMPONENT', 'BLOCK', '{}', true),
	('ef3975a0-ad8d-45db-bc20-b3d4e2a624ae', '771e816e-a9fb-4145-9de2-cf74ac00c19e', 'CVSS_THRESHOLD', 'WARN', '{"minScore": 7.5}', false);


--
-- Data for Name: firewall_quarantine; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.firewall_quarantine VALUES
	('ef9c7e6f-15ed-4216-a58b-6ad20ad4d5ea', 'f620cf41-62e0-4fbf-b47f-8b0f8a825ad5', 'guarded', 'pkg:maven/aopalliance/aopalliance@1.0', NULL, 'aopalliance/aopalliance/1.0/aopalliance-1.0.pom', NULL, 'QUARANTINED', 'UNKNOWN_COMPONENT', NULL, '771e816e-a9fb-4145-9de2-cf74ac00c19e', '{"path": "aopalliance/aopalliance/1.0/aopalliance-1.0.pom", "rules": [{"action": "BLOCK", "reason": "no advisory source has any entry for pkg:maven/aopalliance/aopalliance@1.0", "ruleType": "UNKNOWN_COMPONENT"}], "outcome": "CLEAN", "request": {"user": "admin", "method": "GET", "clientIp": "127.0.0.1"}, "policyName": "Nothing unknown", "componentKey": "pkg:maven/aopalliance/aopalliance@1.0", "decisionReason": "QUARANTINED"}', '2026-12-27 13:27:56.49243+00', '2026-12-27 13:28:05.912718+00', 2, NULL, '2026-12-27 13:27:56.49243+00', NULL, NULL, NULL, NULL, '2026-12-27 13:27:56.49243+00', '2026-12-27 13:27:56.49243+00');


--
-- Data for Name: firewall_repository_config; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.firewall_repository_config VALUES
	('f620cf41-62e0-4fbf-b47f-8b0f8a825ad5', 'QUARANTINE', '771e816e-a9fb-4145-9de2-cf74ac00c19e', 'FAIL_CLOSED', '2026-12-27 13:27:56.077427+00', '2026-12-27 13:27:56.20059+00');


--
-- Data for Name: firewall_violation; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.firewall_violation VALUES
	(1, 'f620cf41-62e0-4fbf-b47f-8b0f8a825ad5', 'guarded', 'pkg:maven/aopalliance/aopalliance@1.0', '771e816e-a9fb-4145-9de2-cf74ac00c19e', 'UNKNOWN_COMPONENT', 'BLOCK', '{}', '2026-12-27 13:27:56.501035+00', '{"ip": "127.0.0.1", "mode": "QUARANTINE", "path": "aopalliance/aopalliance/1.0/aopalliance-1.0.pom", "rule": "UNKNOWN_COMPONENT", "user": "admin", "phase": "enforcement", "method": "GET", "policy": "Nothing unknown", "blocked": true, "sources": [], "decision": "QUARANTINED", "enforced": true, "exempted": false, "failMode": "FAIL_CLOSED", "findings": [], "undecided": false, "confidence": null, "modeSource": "repository-config", "ruleAction": "BLOCK", "ruleReason": "no advisory source has any entry for pkg:maven/aopalliance/aopalliance@1.0", "preExisting": false, "quarantined": true, "findingCount": 0, "quarantineId": "ef9c7e6f-15ed-4216-a58b-6ad20ad4d5ea", "failModeApplied": false, "assignedPolicyId": "771e816e-a9fb-4145-9de2-cf74ac00c19e", "nextEvaluationAt": "2026-12-27T13:27:56.492430Z", "quarantineReason": "UNKNOWN_COMPONENT", "enforcementDeferred": false}');


--
-- Data for Name: flyway_schema_history; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.flyway_schema_history VALUES
	(1, '1', 'initial schema', 'SQL', 'V1__initial_schema.sql', -408607876, 'megarepo', '2026-12-27 14:27:45.950701', 49, true),
	(2, '2', 'seed default data', 'SQL', 'V2__seed_default_data.sql', 1848789643, 'megarepo', '2026-12-27 14:27:46.023741', 15, true),
	(3, '3', 'fix admin password', 'SQL', 'V3__fix_admin_password.sql', 205642938, 'megarepo', '2026-12-27 14:27:46.054674', 3, true),
	(4, '4', 'audit log', 'SQL', 'V4__audit_log.sql', 2060672486, 'megarepo', '2026-12-27 14:27:46.064034', 16, true),
	(5, '5', 'ldap servers', 'SQL', 'V5__ldap_servers.sql', -1898986587, 'megarepo', '2026-12-27 14:27:46.094226', 10, true),
	(6, '6', 'ssl certificates', 'SQL', 'V6__ssl_certificates.sql', 1908406901, 'megarepo', '2026-12-27 14:27:46.111842', 9, true),
	(7, '7', 'add nx viewer role', 'SQL', 'V7__add_nx_viewer_role.sql', -292269773, 'megarepo', '2026-12-27 14:27:46.133343', 4, true),
	(8, '8', 'nvd firewall', 'SQL', 'V8__nvd_firewall.sql', 1546130384, 'megarepo', '2026-12-27 14:27:46.14559', 24, true),
	(9, '9', 'fix maven format string', 'SQL', 'V9__fix_maven_format_string.sql', 1148310618, 'megarepo', '2026-12-27 14:27:46.178848', 7, true),
	(10, '10', 'outbound proxy settings', 'SQL', 'V10__outbound_proxy_settings.sql', 1126607902, 'megarepo', '2026-12-27 14:27:46.190976', 3, true),
	(11, '11', 'firewall policies', 'SQL', 'V11__firewall_policies.sql', -180926744, 'megarepo', '2026-12-27 14:27:46.200087', 9, true),
	(12, '12', 'firewall advisories', 'SQL', 'V12__firewall_advisories.sql', -801022850, 'megarepo', '2026-12-27 14:27:46.216679', 9, true),
	(13, '13', 'firewall violations', 'SQL', 'V13__firewall_violations.sql', 906803202, 'megarepo', '2026-12-27 14:27:46.230183', 8, true),
	(14, '14', 'advisory affected name index', 'SQL', 'V14__advisory_affected_name_index.sql', 1891181663, 'megarepo', '2026-12-27 14:27:46.243882', 1, true),
	(15, '15', 'advisory sync task', 'SQL', 'V15__advisory_sync_task.sql', 1468125406, 'megarepo', '2026-12-27 14:27:46.24872', 2, true),
	(16, '16', 'firewall enforcement', 'SQL', 'V16__firewall_enforcement.sql', 2113978701, 'megarepo', '2026-12-27 14:27:46.255272', 5, true),
	(17, '17', 'firewall quarantine exemptions', 'SQL', 'V17__firewall_quarantine_exemptions.sql', -447660537, 'megarepo', '2026-12-27 14:27:46.264228', 14, true),
	(18, '18', 'firewall migrate nvd whitelist', 'SQL', 'V18__firewall_migrate_nvd_whitelist.sql', -478895288, 'megarepo', '2026-12-27 14:27:46.283289', 2, true),
	(19, '19', 'firewall phase2 tasks', 'SQL', 'V19__firewall_phase2_tasks.sql', -1291781987, 'megarepo', '2026-12-27 14:27:46.289571', 2, true);


--
-- Data for Name: group_members; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.group_members VALUES
	('602a8a43-7952-4205-8945-7320cd047905', '48b0481d-27c0-497a-96b8-ab291a6df520', 0),
	('602a8a43-7952-4205-8945-7320cd047905', '76089dba-a0ac-418f-a2c6-613174ebbeec', 1),
	('602a8a43-7952-4205-8945-7320cd047905', 'cf5184ac-7117-4f27-bd1b-2062bfd10f4b', 2),
	('e1cc685f-b946-484d-8f05-7ede5e4c6739', '19429b3d-6f00-4038-904b-23a125439f49', 0),
	('e1cc685f-b946-484d-8f05-7ede5e4c6739', 'dcfadc16-cd4e-4dc2-a7ef-2807bc1e9cc3', 1),
	('9af0ea80-d95e-48ea-a872-b91023eb979c', '471235ab-fb26-49d5-9481-708c0ae47f89', 0),
	('9af0ea80-d95e-48ea-a872-b91023eb979c', '0cab8b5e-835c-4fcc-834f-46298058a81b', 1),
	('88b6a730-3e25-4129-bcad-b50b975f4401', '7841617f-f910-4507-9b0b-22dba5119ee1', 0),
	('88b6a730-3e25-4129-bcad-b50b975f4401', 'a36963b4-698c-4394-9e63-dc27e47a2fb8', 1),
	('c7b94a0c-5493-4640-81d7-813e6fb5fb7c', 'b2368ec6-4d3c-4396-a566-74c812e65bae', 0),
	('c7b94a0c-5493-4640-81d7-813e6fb5fb7c', 'd9bba3a4-7acc-4672-8d86-b3a3f5ce4b9e', 1),
	('4e159837-6729-4171-b303-2360616a7cfb', '1ffee514-2c61-4185-bd66-d223f77cb2e8', 0),
	('4e159837-6729-4171-b303-2360616a7cfb', '48b0481d-27c0-497a-96b8-ab291a6df520', 1);


--
-- Data for Name: ldap_servers; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.ldap_servers VALUES
	('07465400-972c-4891-8fa5-33740d0e2ea4', 'directory', 1, 'ldaps', 'ldap.example.com', 636, 'dc=example,dc=com', 'SIMPLE', 'cn=upgrade-test', 'upgrade-test-ldap', 5, 0, 0, 'ou=people', true, 'inetOrgPerson', 'uid', 'cn', 'mail', false, 'STATIC', NULL, false, NULL, NULL, NULL, NULL, NULL, false, '2026-12-27 13:27:56.893424+00', '2026-12-27 13:27:56.893424+00');


--
-- Data for Name: negative_cache; Type: TABLE DATA; Schema: public; Owner: -
--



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
	('nx-all', 'wildcard', 'All permissions', true, '{"pattern": "nexus:*"}', '2026-12-27 13:27:46.03069+00'),
	('nx-repository-view-*-*-*', 'repository-view', 'All repository view permissions', true, '{"format": "*", "actions": "*", "repository": "*"}', '2026-12-27 13:27:46.03069+00'),
	('nx-repository-admin-*-*-*', 'repository-admin', 'All repository admin permissions', true, '{"format": "*", "actions": "*", "repository": "*"}', '2026-12-27 13:27:46.03069+00'),
	('nx-blobstores-all', 'application', 'All blob store permissions', true, '{"domain": "blobstores", "actions": "*"}', '2026-12-27 13:27:46.03069+00'),
	('nx-users-all', 'application', 'All user permissions', true, '{"domain": "users", "actions": "*"}', '2026-12-27 13:27:46.03069+00'),
	('nx-roles-all', 'application', 'All role permissions', true, '{"domain": "roles", "actions": "*"}', '2026-12-27 13:27:46.03069+00'),
	('nx-repository-view-*-*-browse', 'repository-view', 'Browse all repositories', true, '{"format": "*", "actions": "browse", "repository": "*"}', '2026-12-27 13:27:46.03069+00'),
	('nx-repository-view-*-*-read', 'repository-view', 'Read all repositories', true, '{"format": "*", "actions": "read", "repository": "*"}', '2026-12-27 13:27:46.03069+00');


--
-- Data for Name: repositories; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.repositories VALUES
	('76089dba-a0ac-418f-a2c6-613174ebbeec', 'maven-releases', 'maven2', 'HOSTED', true, 'maven-releases', '{}', '2026-12-27 13:27:50.866537+00', '2026-12-27 13:27:50.866537+00'),
	('cf5184ac-7117-4f27-bd1b-2062bfd10f4b', 'maven-snapshots', 'maven2', 'HOSTED', true, 'maven-snapshots', '{}', '2026-12-27 13:27:50.884138+00', '2026-12-27 13:27:50.884138+00'),
	('48b0481d-27c0-497a-96b8-ab291a6df520', 'maven-central', 'maven2', 'PROXY', true, 'maven-central', '{"proxy": {"remoteUrl": "https://repo1.maven.org/maven2/"}}', '2026-12-27 13:27:50.924225+00', '2026-12-27 13:27:50.924225+00'),
	('602a8a43-7952-4205-8945-7320cd047905', 'maven-public', 'maven2', 'GROUP', true, 'maven-public', '{"group": {"memberNames": ["maven-central", "maven-releases", "maven-snapshots"]}}', '2026-12-27 13:27:50.934116+00', '2026-12-27 13:27:50.934116+00'),
	('dcfadc16-cd4e-4dc2-a7ef-2807bc1e9cc3', 'npm-hosted', 'npm', 'HOSTED', true, 'npm-hosted', '{}', '2026-12-27 13:27:51.072791+00', '2026-12-27 13:27:51.072791+00'),
	('19429b3d-6f00-4038-904b-23a125439f49', 'npm-proxy', 'npm', 'PROXY', true, 'npm-proxy', '{"proxy": {"remoteUrl": "https://registry.npmjs.org/"}}', '2026-12-27 13:27:51.08167+00', '2026-12-27 13:27:51.08167+00'),
	('e1cc685f-b946-484d-8f05-7ede5e4c6739', 'npm-public', 'npm', 'GROUP', true, 'npm-public', '{"group": {"memberNames": ["npm-proxy", "npm-hosted"]}}', '2026-12-27 13:27:51.114281+00', '2026-12-27 13:27:51.114281+00'),
	('0cab8b5e-835c-4fcc-834f-46298058a81b', 'pypi-hosted', 'pypi', 'HOSTED', true, 'pypi-hosted', '{}', '2026-12-27 13:27:51.133525+00', '2026-12-27 13:27:51.133525+00'),
	('471235ab-fb26-49d5-9481-708c0ae47f89', 'pypi-proxy', 'pypi', 'PROXY', true, 'pypi-proxy', '{"proxy": {"remoteUrl": "https://pypi.org/simple/"}}', '2026-12-27 13:27:51.139778+00', '2026-12-27 13:27:51.139778+00'),
	('9af0ea80-d95e-48ea-a872-b91023eb979c', 'pypi-public', 'pypi', 'GROUP', true, 'pypi-public', '{"group": {"memberNames": ["pypi-proxy", "pypi-hosted"]}}', '2026-12-27 13:27:51.146491+00', '2026-12-27 13:27:51.146491+00'),
	('a36963b4-698c-4394-9e63-dc27e47a2fb8', 'nuget-hosted', 'nuget', 'HOSTED', true, 'nuget-hosted', '{}', '2026-12-27 13:27:51.157167+00', '2026-12-27 13:27:51.157167+00'),
	('7841617f-f910-4507-9b0b-22dba5119ee1', 'nuget-proxy', 'nuget', 'PROXY', true, 'nuget-proxy', '{"proxy": {"remoteUrl": "https://api.nuget.org/v3/index.json"}}', '2026-12-27 13:27:51.16137+00', '2026-12-27 13:27:51.16137+00'),
	('88b6a730-3e25-4129-bcad-b50b975f4401', 'nuget-public', 'nuget', 'GROUP', true, 'nuget-public', '{"group": {"memberNames": ["nuget-proxy", "nuget-hosted"]}}', '2026-12-27 13:27:51.165524+00', '2026-12-27 13:27:51.165524+00'),
	('f8b7685e-7744-4943-97ca-20c96f792bf8', 'raw-hosted', 'raw', 'HOSTED', true, 'raw-hosted', '{}', '2026-12-27 13:27:51.174818+00', '2026-12-27 13:27:51.174818+00'),
	('d9bba3a4-7acc-4672-8d86-b3a3f5ce4b9e', 'docker-hosted', 'docker', 'HOSTED', true, 'docker-hosted', '{}', '2026-12-27 13:27:51.179354+00', '2026-12-27 13:27:51.179354+00'),
	('b2368ec6-4d3c-4396-a566-74c812e65bae', 'docker-hub-proxy', 'docker', 'PROXY', true, 'docker-hub-proxy', '{"proxy": {"remoteUrl": "https://registry-1.docker.io/"}}', '2026-12-27 13:27:51.183848+00', '2026-12-27 13:27:51.183848+00'),
	('c7b94a0c-5493-4640-81d7-813e6fb5fb7c', 'docker-public', 'docker', 'GROUP', true, 'docker-public', '{"group": {"memberNames": ["docker-hub-proxy", "docker-hosted"]}}', '2026-12-27 13:27:51.188701+00', '2026-12-27 13:27:51.188701+00'),
	('16734896-72c9-496f-84dd-bb213c1c71de', 'team-files', 'raw', 'HOSTED', true, 'team', '{}', '2026-12-27 13:27:53.118244+00', '2026-12-27 13:27:53.118244+00'),
	('1ffee514-2c61-4185-bd66-d223f77cb2e8', 'team-releases', 'maven2', 'HOSTED', true, 'team', '{"storage": {"writePolicy": "ALLOW_ONCE"}}', '2026-12-27 13:27:53.201739+00', '2026-12-27 13:27:53.201739+00'),
	('bc254023-ca28-4d73-b8a6-51ce99f8b0e3', 'partner', 'maven2', 'PROXY', true, 'team', '{"proxy": {"password": "upgrade-test-upstream", "username": "upgrade-test", "remoteUrl": "https://repo1.maven.org/maven2/"}}', '2026-12-27 13:27:53.282235+00', '2026-12-27 13:27:53.282235+00'),
	('f620cf41-62e0-4fbf-b47f-8b0f8a825ad5', 'guarded', 'maven2', 'PROXY', true, 'team', '{"proxy": {"remoteUrl": "https://repo1.maven.org/maven2/"}}', '2026-12-27 13:27:53.356493+00', '2026-12-27 13:27:53.356493+00'),
	('4e159837-6729-4171-b303-2360616a7cfb', 'team-maven', 'maven2', 'GROUP', true, 'team', '{"group": {"memberNames": ["team-releases", "maven-central"]}}', '2026-12-27 13:27:53.434918+00', '2026-12-27 13:27:53.434918+00');


--
-- Data for Name: repository_cleanup_policies; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: role_privileges; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.role_privileges VALUES
	('nx-admin', 'nx-all'),
	('nx-anonymous', 'nx-repository-view-*-*-browse'),
	('nx-anonymous', 'nx-repository-view-*-*-read'),
	('nx-viewer', 'nx-repository-view-*-*-browse'),
	('nx-viewer', 'nx-repository-view-*-*-read'),
	('team-deployer', 'nx-repository-view-*-*-read'),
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
	('nx-admin', 'nx-admin', 'Administrator Role', 'default', true, '2026-12-27 13:27:46.03069+00', '2026-12-27 13:27:46.03069+00'),
	('nx-anonymous', 'nx-anonymous', 'Anonymous Role', 'default', true, '2026-12-27 13:27:46.03069+00', '2026-12-27 13:27:46.03069+00'),
	('nx-viewer', 'nx-viewer', 'Read-only viewer role (default for LDAP users)', 'default', true, '2026-12-27 13:27:46.139536+00', '2026-12-27 13:27:46.139536+00'),
	('team-deployer', 'Team deployer', 'May publish', 'default', false, '2026-12-27 13:27:52.444268+00', '2026-12-27 13:27:52.444268+00');


--
-- Data for Name: routing_rules; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.routing_rules VALUES
	('no-internal', 'Upgrade test', 'BLOCK', '{"patterns": ["^com/example/.*"]}', '2026-12-27 13:27:56.81328+00');


--
-- Data for Name: scheduled_tasks; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.scheduled_tasks VALUES
	('673fa7f3-c92e-4e96-b366-4e78d4606466', 'Advisory sync (repository firewall)', 'security.advisory.sync', '0 30 2 * * ?', '{}', true, 'WAITING', NULL, NULL, '2026-12-27 14:27:46.251168+00', NULL, '2026-12-27 13:27:46.251168+00'),
	('ea6db10e-574d-44a2-bf3a-2398f1f9219b', 'Firewall quarantine re-evaluation', 'security.firewall.quarantine.reevaluate', '0 */15 * * * ?', '{}', true, 'WAITING', NULL, NULL, '2026-12-27 13:42:46.293019+00', NULL, '2026-12-27 13:27:46.293019+00'),
	('34080c38-3861-4f8a-9c40-f933d56f91c9', 'Firewall exemption expiry', 'security.firewall.exemption.expiry', '0 0 6 * * ?', '{}', true, 'WAITING', NULL, NULL, '2026-12-27 15:27:46.293019+00', NULL, '2026-12-27 13:27:46.293019+00'),
	('96f0dfed-3fc5-4732-9260-19015cb4b0ab', 'Firewall component facts resolution', 'security.firewall.facts.resolve', '0 3/10 * * * ?', '{}', true, 'WAITING', NULL, NULL, '2026-12-27 13:47:46.293019+00', NULL, '2026-12-27 13:27:46.293019+00'),
	('c98c2fb4-4d31-40e0-b350-ed9794205bf4', 'Cleanup repositories', 'repository.cleanup', '0 0 1 * * ?', '{}', true, 'WAITING', NULL, NULL, '2026-12-28 01:00:00+00', NULL, '2026-12-27 13:27:46.03069+00'),
	('7ea807c6-e43a-4b87-8704-08ed249ccc19', 'Compact blob store', 'blobstore.compact', '0 0 2 * * ?', '{"blobStoreName": "default"}', true, 'WAITING', NULL, NULL, '2026-12-28 02:00:00+00', NULL, '2026-12-27 13:27:46.03069+00'),
	('2e84f5d7-c8cd-437a-bc64-a29b1490a3e1', 'Purge negative cache', 'proxy.negative-cache.purge', '0 */15 * * * ?', '{}', true, 'WAITING', NULL, NULL, '2026-12-27 13:30:00+00', NULL, '2026-12-27 13:27:46.03069+00'),
	('a613a598-ffbb-4525-ba65-028803c1f46e', 'NVD firewall sync', 'security.nvd.sync', '0 0 3 * * ?', '{}', true, 'WAITING', NULL, NULL, '2026-12-28 03:00:00+00', NULL, '2026-12-27 13:27:46.150866+00');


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
	('anonymous', 'Anonymous', 'User', 'anonymous@example.com', '$2a$10$PA.MVRspi1fFbheoNZtGOOTeOY9Q2LiaHZKbkWRORPF5wvvpKHhQS', 'ACTIVE', 'default', '2026-12-27 13:27:46.03069+00', '2026-12-27 13:27:46.03069+00'),
	('admin', 'Administrator', '', 'admin@example.com', '$2a$10$QaiIyIMXB2LsGY.9A7TG3OmkwzXfTqAZ4U3ZjeCF3QID2u4k3Xb9i', 'ACTIVE', 'default', '2026-12-27 13:27:46.03069+00', '2026-12-27 13:27:52.331468+00'),
	('deployer', 'Upgrade', 'Test', 'deployer@example.com', '$2a$10$q5S69CrjFxFPoPizhIMu7eV5OAqfLcni/o26ae7jHItifYWMLKSEy', 'ACTIVE', 'default', '2026-12-27 13:27:52.69472+00', '2026-12-27 13:27:52.69472+00'),
	('former-colleague', 'Upgrade', 'Test', 'former-colleague@example.com', '$2a$10$11qrLHr9boWopejNH2yDQe6nmIHL.iQKgaw7fxBdK5s3X52/RbyUG', 'DISABLED', 'default', '2026-12-27 13:27:52.846525+00', '2026-12-27 13:27:52.936005+00');


--
-- Name: audit_log_id_seq; Type: SEQUENCE SET; Schema: public; Owner: -
--

SELECT pg_catalog.setval('public.audit_log_id_seq', 45, true);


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
-- Name: components components_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.components
    ADD CONSTRAINT components_pkey PRIMARY KEY (id);


--
-- Name: components components_repository_id_namespace_name_version_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.components
    ADD CONSTRAINT components_repository_id_namespace_name_version_key UNIQUE (repository_id, namespace, name, version);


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
-- Name: negative_cache negative_cache_repository_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.negative_cache
    ADD CONSTRAINT negative_cache_repository_id_fkey FOREIGN KEY (repository_id) REFERENCES public.repositories(id) ON DELETE CASCADE;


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


