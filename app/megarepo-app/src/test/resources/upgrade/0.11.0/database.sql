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
-- Name: instance_secrets; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.instance_secrets (
    name character varying(100) NOT NULL,
    value text NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL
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
	('79b2a660-82fc-46a6-95a2-2fbe8095af0f', '7a5bfd49-52c5-499b-bc36-74874b3aea58', '59a9228c-0b34-4f85-8f93-e220ea1995aa', 'nuget', 'v3-flatcontainer/upgrade.library/1.0.0/upgrade.library.nuspec', 'nuget-hosted@vol-00/chap-001/f92e72ad-8443-43d6-a7c0-7ae05eb500ae', 'application/xml', 245, '219bf8c11e30a5fd502e91cf78417d7c', 'b2f88df20b0dc40a5439fcc2f027690b3272218a', '282f09924e085752f5e50f932c3999bad88cd212b01f42c27dd6a8e0b061a2ca', 'c2203b2593299a725a1a5ae9009e4e6c7756d897a2d21e5e058bc7dec4e5c91b950ded97578771e4af8bd7f4b6221c6ecd486a43a5db54e18bfa0254033ce5d7', false, NULL, '2026-12-27 15:28:58.531047+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 15:28:58.531047+00', '2026-12-27 15:28:58.531047+00'),
	('fa88a174-ed25-4f5e-b761-c6cf40f4b162', '34e73ff2-58d0-4d31-a44f-1138b215d590', '50ca7cb2-5bb3-48a7-8e5e-864a9506e4c8', 'maven2', 'com/example/upgrade/library/1.0.0/library-1.0.0.pom', 'maven-releases@vol-00/chap-001/c6f389fb-1c4c-40a6-8e1d-879141f50b16', 'application/xml', 189, '72255956eda78fe9aecafac55f6db8ab', '8ef02caffdffba9327f45d2c486e1de0b4f97a4c', '518d3cdd9315154a5afd78343ffcda000d74d175bff7dc4a348f1bc99bd85f96', '8a0f2086aa8e364db2057e5c67e9c7a0b35d39fe40e372ad28b63ba6d98c13bf05034bf89789027168a4a9bdb583ea327d430b190e682813380166074cd08d54', false, '2026-12-27 15:29:06.683734+00', '2026-12-27 15:28:57.622172+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 15:28:57.622172+00', '2026-12-27 15:28:57.622172+00'),
	('05754c53-07c7-4f4b-9674-4595294ce28e', '0748dfc8-23f7-462b-9a5c-67d94d0c45eb', 'dcca0cbe-c8b1-4da5-bb70-772caa0812b9', 'maven2', 'com/example/upgrade/library/1.1.0-SNAPSHOT/library-1.1.0-20260101.120000-1.jar', 'maven-snapshots@vol-00/chap-000/2ebeb8e6-a233-467b-af39-2bfecdcef286', 'application/octet-stream', 275, 'c29398874c3417c02086ecabf1b51e36', 'b8f08b534232f68213d4a3b14fc3f6497763aab1', 'ac3f6aee59b1869baf025e77302302aaa803c8db27ca34e8f685933618bcff3d', '71a13f50ad2bb0eb2fa4747a8ce8cac3e5e379437c3ba38630403eac2b2567902172da349a468aa5e4bd1284dc2b4d976f15af18e308585b39a5117ccab93e8d', false, '2026-12-27 15:29:06.745846+00', '2026-12-27 15:28:57.691991+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 15:28:57.691991+00', '2026-12-27 15:28:57.691991+00'),
	('a0f1b2fd-0d70-4e8e-a5dc-8252294994ca', '0748dfc8-23f7-462b-9a5c-67d94d0c45eb', 'dcca0cbe-c8b1-4da5-bb70-772caa0812b9', 'maven2', 'com/example/upgrade/library/1.1.0-SNAPSHOT/library-1.1.0-20260101.120000-1.pom', 'maven-snapshots@vol-00/chap-001/0494e91f-a1ed-4f25-bad2-377d466dbdd2', 'application/xml', 198, '2dbbe998b4d8f86b97e185513495a6ed', '6d9ebc9945db26667eb55f38a542931d8b9dffe6', 'cbe2cb98fdcb4bfb2b8429db85688dcaf3c27db64f3d31722027595386889655', 'cc13cb4d01a2e2e9535f73c17f4906dc3fa255e25806f31ba309721685ab7f7285c38a36736b57c285a5d9d37a06cd99237c8644a8a463e034cd2df44de9081f', false, '2026-12-27 15:29:06.80858+00', '2026-12-27 15:28:57.758547+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 15:28:57.758547+00', '2026-12-27 15:28:57.758547+00'),
	('1ca5a6b7-4f98-42e2-a024-158c2ffc3063', '48d78e8c-dbc8-4f4b-a82a-a08b2ddf1367', 'd5441149-ac20-4729-ba89-51ad0cbfd31d', 'maven2', 'com/example/upgrade/library/2.0.0/library-2.0.0.jar', 'team@vol-00/chap-000/f2327fe8-35b9-47b2-b5b9-2b0b72f79e87', 'application/octet-stream', 266, 'acc37315fc8e18362ef116bafa60ec4e', '5ae8e2ebd4a46e753c55603da6957b143e3732bf', '0207e10831351a4832dd8e3ca832227453d868ba43481ddab2fd083d3583fc53', '180000ec6f6d035b40c821547ad52e9f2d516bc9329181c39b5dcb929bd6a6214c1e114ae7871170cf9f83b0e97c615d7b5e0b7641c69174949680de27c9a09c', false, '2026-12-27 15:29:06.87263+00', '2026-12-27 15:28:57.831553+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 15:28:57.831553+00', '2026-12-27 15:28:57.831553+00'),
	('1e54e4e9-bbb7-4eeb-be6e-df7725d447bf', '48d78e8c-dbc8-4f4b-a82a-a08b2ddf1367', 'd5441149-ac20-4729-ba89-51ad0cbfd31d', 'maven2', 'com/example/upgrade/library/2.0.0/library-2.0.0.pom', 'team@vol-00/chap-001/3cbd07f1-fc42-4fa6-9ac2-f944b9a0c097', 'application/xml', 189, '7fc583362bdd7d83e2f4ff097c3a8305', 'dc7a950a26d2b7daf49d6ae0ec375a35f0c5500f', '0318f77664761d84144bd9445518e8ed414dda22ff655a48b55f768718b3a5a0', '4d767eb461e61684593f6e1c5c6bbe64b666ff251138bb5d8365c9400f8f83c9238e7b5c70298b97e389c495920f2d341f7e97f90b3efef93c177950a6707df9', false, '2026-12-27 15:29:06.937119+00', '2026-12-27 15:28:57.897951+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 15:28:57.897951+00', '2026-12-27 15:28:57.897951+00'),
	('fd85f9df-d95d-4edb-8f1a-bf788424a20d', '2016a1f7-6613-4c97-b5c3-4120356bdec2', '1a9634b8-eec8-419f-901c-ef5d0c7b34d3', 'npm', '-/upgrade-library-1.0.0.tgz', 'npm-hosted@vol-00/chap-000/19ddff1e-6de4-4ef6-bcf9-912e8d7209d8', 'application/gzip', 206, '51b87bd28fd052f6271dc177e51bdd86', '6f36341689ab79e3224133af0583704308bbdc89', 'e745b2c2494ddde585846c6f37d33880877f56924bc6a3cd11f2a5931e12a178', '7ba0ee5ca11b580616ad3b794d0ffbf58af4982a9d802f760e37658b1a39902e5f9ae8e9802bd583a4285766fe51903d4a62cfaeb23e11a62f814074b4c939d9', false, '2026-12-27 15:29:07.067011+00', '2026-12-27 15:28:57.985587+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 15:28:57.985587+00', '2026-12-27 15:28:57.985587+00'),
	('196a3c7d-543f-4e74-a1bd-6d9857a97dc4', '2016a1f7-6613-4c97-b5c3-4120356bdec2', '2f8c3d29-7f4a-4b1e-b139-301067c51e1d', 'npm', '-/upgrade-library-1.1.0.tgz', 'npm-hosted@vol-00/chap-001/c0a81b71-ff55-40da-b405-3a276e6218a8', 'application/gzip', 206, '038f0daa046ca8e285ed72e2e74a9160', '957dfea2dc3cacdeb83a81db0dd9563ce2e8d659', '087d3cb860c60a19bc7eae6a3f9f3ca5ef5782e7ebd520f07b411db57d699677', '846ff84f379ba26a9472beca5e60cfbcb0ec888dd0f20f20b4e9c463ea4c92a1a376669686b916ae9220aaf87b0e208687dc7688fcd6a719359e419415de28b8', false, '2026-12-27 15:29:07.131981+00', '2026-12-27 15:28:58.143514+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 15:28:58.143514+00', '2026-12-27 15:28:58.143514+00'),
	('8aa23717-7f08-4421-91ec-bbd20ea0ec7d', '2016a1f7-6613-4c97-b5c3-4120356bdec2', 'b3dbd172-08e8-44ae-9f8c-dde053e9bb98', 'npm', '@upgrade/scoped/-/scoped-1.0.0.tgz', 'npm-hosted@vol-00/chap-002/23c36f02-babe-4884-94c4-172a53c4f1ab', 'application/gzip', 206, '78423e8174a838e0e419b52562060c70', 'ef63b2095e394b5b0e5fbf2c157f22c834be101d', 'e5994efee3ffbb7d61013fb4cb6134227dc23dcf6c4b1d8947c8c409313fd347', '8fb997e2c20eea07cb34d5fd1a44f37b9bbd1e3ef64ca73a8536c34855cddf43967fc42427fe6c6d534cce377ea5b111fc2e3621c2fca4c1d2c5020d8fc3c8d6', false, '2026-12-27 15:29:07.195955+00', '2026-12-27 15:28:58.289515+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 15:28:58.289515+00', '2026-12-27 15:28:58.289515+00'),
	('450c48a2-ba11-4f1c-9eac-dba2bf6e5afc', 'edf1ffc0-12c6-4bff-a5e9-e888d70d901d', '5d2064ef-59ec-4e1f-bdf9-ee167afdde3c', 'pypi', 'packages/upgrade_library-1.0.0-py3-none-any.whl', 'pypi-hosted@vol-00/chap-000/00c14562-5892-4582-9fea-a5d928827672', 'application/octet-stream', 367, 'bbca5a4e3b571e4f5591003cbe4af6a5', 'bf2675ddd6fb282a519d433cf2aca506f68f2304', 'c94d409dd1798f1f56418239152657d8a51036651c0830eae0c044e90eaa1f2f', '3d5526860cd2742afac5fd0cc49a301d9d8a098be4da979b93ea121e3d6969ba99c5a1161da232e867816c6a8a7c9dbde9f3588fa856b43d9b9a483bb55a64e4', false, '2026-12-27 15:29:07.259995+00', '2026-12-27 15:28:58.44487+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 15:28:58.44487+00', '2026-12-27 15:28:58.44487+00'),
	('0ba6d3e2-417a-4226-ab6e-d98f7fd14aa0', '7a5bfd49-52c5-499b-bc36-74874b3aea58', '59a9228c-0b34-4f85-8f93-e220ea1995aa', 'nuget', 'v3-flatcontainer/upgrade.library/1.0.0/upgrade.library.1.0.0.nupkg', 'nuget-hosted@vol-00/chap-000/b63719a3-8724-4972-a1f4-10246016dca9', 'application/zip', 507, 'e980e1b83e2815b14b62e86a9755e6f4', '9c38fc95add2f835c7d5d5f2b16dda072ae6ca45', '7bdb1f2754d03884c6340287b3430040ed1a0c7ef4242456bf13dfd7765445d1', '546d1e30d6340947c5a869c133c10d07151e100cb3426142295f02c31f2a7a1eed74fccd4dbddb06d1085e272cfc48dad3165649312e8cddf104e38758483102', false, '2026-12-27 15:29:07.324575+00', '2026-12-27 15:28:58.528555+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 15:28:58.528555+00', '2026-12-27 15:28:58.528555+00'),
	('93437398-0708-4262-9059-5371a497393b', 'e549e8df-7255-49b7-b787-3f8c6c7f0f17', '2a823fb5-715c-4785-b228-9ef501777b2b', 'raw', 'docs/every-byte.bin', 'team@vol-00/chap-002/a20e34bb-863c-4e06-a098-07ef9a78a1da', 'application/octet-stream', 256, 'e2c865db4162bed963bfaa9ef6ac18f0', '4916d6bdb7f78e6803698cab32d1586ea457dfc8', '40aff2e9d2d8922e47afd4648e6967497158785fbd1da870e7110266bf944880', '1e7b80bc8edc552c8feeb2780e111477e5bc70465fac1a77b29b35980c3f0ce4a036a6c9462036824bd56801e62af7e9feba5c22ed8a5af877bf7de117dcac6d', false, '2026-12-27 15:29:07.391163+00', '2026-12-27 15:28:58.602569+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 15:28:58.602569+00', '2026-12-27 15:28:58.602569+00'),
	('57198e32-ab16-49b1-8b5a-30828e382151', '8f418ab1-767b-48ad-9e55-ee825799c51f', 'aea92a32-153b-479d-a785-147e78a5092d', 'raw', 'hello.txt', 'raw-hosted@vol-00/chap-000/661dac5a-8c31-45bd-9914-c0e90fed407d', 'text/plain', 30, '1f2fde9fa86c855915c5d5635bb4f1d7', 'e53a400df6b92b2813aed3f47560803cb253b12e', '958c0c961c4931801379eb9f4b0b6a2ea8ca0a1a9949d1ab210854d732910e55', '532981ccc142be732502929ad55aedc117471105c7775f1566b2fb0493574c9924cd4831699dfa3de1dc22ffb61bc8b2f9b81fd40931a27ebad30143e5d91bd2', false, '2026-12-27 15:29:07.45416+00', '2026-12-27 15:28:58.669001+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 15:28:58.669001+00', '2026-12-27 15:28:58.669001+00'),
	('3410d81a-e943-4345-b5a4-670f96f08454', '15465c18-ab24-4c55-8e95-82e1f28b15d4', NULL, 'docker', 'v2/team/app/blobs/sha256:505df69359d726fec83d6f5fad0ef76eb740d832869506f09bf50a0786dfb5cb', 'docker-hosted@vol-00/chap-001/799d26d4-2f15-46a6-b526-7796f15cafdd', 'application/octet-stream', 108, NULL, NULL, '505df69359d726fec83d6f5fad0ef76eb740d832869506f09bf50a0786dfb5cb', NULL, false, NULL, '2026-12-27 15:28:58.97761+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 15:28:58.97761+00', '2026-12-27 15:28:59.050559+00'),
	('b3f3a36d-466a-4fe1-b2ef-0e679bf26d26', '15465c18-ab24-4c55-8e95-82e1f28b15d4', NULL, 'docker', 'v2/team/app/blobs/sha256:519bbf4427ce65cd05f107f39ad9b781e44ef756339f8343303f898f41e110d0', 'docker-hosted@vol-00/chap-000/09f8937c-ce82-49dd-98e6-3974dfcfdb6c', 'application/octet-stream', 86, NULL, NULL, '519bbf4427ce65cd05f107f39ad9b781e44ef756339f8343303f898f41e110d0', NULL, false, NULL, '2026-12-27 15:28:58.819579+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 15:28:58.819579+00', '2026-12-27 15:28:59.050559+00'),
	('4f1df3d6-bcdb-4439-8d62-3a5a9a58ef31', '15465c18-ab24-4c55-8e95-82e1f28b15d4', NULL, 'docker', 'v2/team/app/manifests/1.0', 'docker-hosted@vol-00/chap-002/b33a4516-9cee-473e-b031-cddfc078d063', 'application/vnd.docker.distribution.manifest.v2+json', 439, NULL, NULL, '6f8a406162bf4131a9a49b51bc56e6f9836b9c6bf556695e7eafd8285996a1e3', NULL, false, '2026-12-27 15:29:07.650888+00', '2026-12-27 15:28:59.050559+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 15:28:59.050559+00', '2026-12-27 15:28:59.050559+00'),
	('91245223-9998-413e-a6d1-2b6930d063f9', '15465c18-ab24-4c55-8e95-82e1f28b15d4', NULL, 'docker', 'v2/team/app/manifests/sha256:6f8a406162bf4131a9a49b51bc56e6f9836b9c6bf556695e7eafd8285996a1e3', 'docker-hosted@vol-00/chap-002/b33a4516-9cee-473e-b031-cddfc078d063', 'application/vnd.docker.distribution.manifest.v2+json', 439, NULL, NULL, '6f8a406162bf4131a9a49b51bc56e6f9836b9c6bf556695e7eafd8285996a1e3', NULL, false, '2026-12-27 15:29:07.650888+00', '2026-12-27 15:28:59.050559+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 15:28:59.050559+00', '2026-12-27 15:28:59.050559+00'),
	('fc89216e-6ce2-402b-bda1-e616e3deae51', 'dcdcd031-f9ab-4c5f-909e-e90ce14dbb7d', '746630b0-270b-460b-a697-3b9003b68a1e', 'maven2', 'aopalliance/aopalliance/1.0/aopalliance-1.0.jar', 'team@vol-00/chap-003/033f2e28-4e65-4a7a-91b2-57cdd7a989c2', 'application/java-archive', 4467, '04177054e180d09e3998808efa0401c7', '0235ba8b489512805ac13a8f9ea77a1ca5ebe3e8', '0addec670fedcd3f113c5c8091d783280d23f75e3acb841b61a9cdb079376a08', '3f44a932d8c00cfeee2eb057bcd7c301a2d029063e0a916e1e20b3aec4877d19d67a2fd8aaf58fa2d5a00133d1602128a7f50912ffb6cabc7b0fdc7fbda3f8a1', false, '2026-12-27 15:29:07.782752+00', '2026-12-27 15:28:59.522591+00', 'proxy', NULL, '{}', '2026-12-27 15:28:59.522591+00', '2026-12-27 15:28:59.522591+00'),
	('18901ee5-c5ce-43be-9806-764ffc522579', '226e6d6e-2239-470e-acfe-236f19edad64', '3ec441f6-fca4-491f-81a1-e7b3fac7ca06', 'maven2', 'aopalliance/aopalliance/1.0/aopalliance-1.0.pom', 'team@vol-00/chap-004/23aab58c-6c4b-4a97-af62-8dbaeee24eac', 'text/xml', 363, '9888dc04fe79d5afcf43e2697691fff9', '5128a2b0efbba460a1178d07773618e0986ea152', '26e82330157d6b844b67a8064945e206581e772977183e3e31fec6058aa9a59b', 'e15970e4dfe9a5df2d105a5f220f9950b0932e3e3d50534098e21ba2a602da375ecc17e5c0e54af8cf120da50c9148e749ed87e5153353b53bf92f8fced47425', false, '2026-12-27 15:29:07.84481+00', '2026-12-27 15:29:00.054696+00', 'proxy', NULL, '{}', '2026-12-27 15:29:00.054696+00', '2026-12-27 15:29:00.054696+00'),
	('c5ca5f56-1217-4081-8327-6c515593f1b1', '34e73ff2-58d0-4d31-a44f-1138b215d590', '50ca7cb2-5bb3-48a7-8e5e-864a9506e4c8', 'maven2', 'com/example/upgrade/library/1.0.0/library-1.0.0.jar', 'maven-releases@vol-00/chap-000/16c41c16-5764-4259-bb16-827a6ffa06d1', 'application/octet-stream', 266, '530541ffe033805c3e735cbc1970d1e9', 'd203f39514bdb332e382e4b508ed59a2387cddb7', 'b7b6060b3b801e0130da7d4b19aa79ffc07f34156f34e81b2b97d68c26a9e19d', '7697c8d9eb7f8f929e17d3e393d527683ada7c83ced367c88b8efc10f41551898a60f8c5cf101f49c0b43752bc60471d9ece7d9b156b417340d25d16b93c1cd7', false, '2026-12-27 15:29:06.619289+00', '2026-12-27 15:28:57.547197+00', 'deployer', '127.0.0.1', '{}', '2026-12-27 15:28:57.547197+00', '2026-12-27 15:28:57.547197+00'),
	('9579c716-1e2e-41bf-bc9b-2714442dc114', '6d66d64c-50db-4b45-a8e9-607b59bc4e86', '4036e044-dfe7-4911-9677-f1dc6cae8891', 'maven2', 'aopalliance/aopalliance/1.0/aopalliance-1.0.jar', 'maven-central@vol-00/chap-000/e819d19f-5ada-4dbe-bbaf-0bf6fe80a432', 'application/java-archive', 4467, '04177054e180d09e3998808efa0401c7', '0235ba8b489512805ac13a8f9ea77a1ca5ebe3e8', '0addec670fedcd3f113c5c8091d783280d23f75e3acb841b61a9cdb079376a08', '3f44a932d8c00cfeee2eb057bcd7c301a2d029063e0a916e1e20b3aec4877d19d67a2fd8aaf58fa2d5a00133d1602128a7f50912ffb6cabc7b0fdc7fbda3f8a1', false, '2026-12-27 15:29:07.713131+00', '2026-12-27 15:28:59.390114+00', 'proxy', NULL, '{}', '2026-12-27 15:28:59.390114+00', '2026-12-27 15:28:59.390114+00');


--
-- Data for Name: audit_log; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.audit_log VALUES
	(1, '2026-12-27 15:28:57.550761+00', 'deployer', 'UPLOAD', 'maven-releases', 'com/example/upgrade/library/1.0.0/library-1.0.0.jar', NULL, 266, '127.0.0.1', 'maven2', NULL),
	(2, '2026-12-27 15:28:57.624077+00', 'deployer', 'UPLOAD', 'maven-releases', 'com/example/upgrade/library/1.0.0/library-1.0.0.pom', NULL, 189, '127.0.0.1', 'maven2', NULL),
	(3, '2026-12-27 15:28:57.693764+00', 'deployer', 'UPLOAD', 'maven-snapshots', 'com/example/upgrade/library/1.1.0-SNAPSHOT/library-1.1.0-20260101.120000-1.jar', NULL, 275, '127.0.0.1', 'maven2', NULL),
	(4, '2026-12-27 15:28:57.760375+00', 'deployer', 'UPLOAD', 'maven-snapshots', 'com/example/upgrade/library/1.1.0-SNAPSHOT/library-1.1.0-20260101.120000-1.pom', NULL, 198, '127.0.0.1', 'maven2', NULL),
	(5, '2026-12-27 15:28:57.833042+00', 'deployer', 'UPLOAD', 'team-releases', 'com/example/upgrade/library/2.0.0/library-2.0.0.jar', NULL, 266, '127.0.0.1', 'maven2', NULL),
	(6, '2026-12-27 15:28:57.899478+00', 'deployer', 'UPLOAD', 'team-releases', 'com/example/upgrade/library/2.0.0/library-2.0.0.pom', NULL, 189, '127.0.0.1', 'maven2', NULL),
	(7, '2026-12-27 15:28:57.989479+00', 'deployer', 'UPLOAD', 'npm-hosted', 'upgrade-library', NULL, 742, '127.0.0.1', 'npm', NULL),
	(8, '2026-12-27 15:28:58.06698+00', 'deployer', 'DOWNLOAD', 'npm-hosted', 'upgrade-library', NULL, 623, '127.0.0.1', 'npm', 16),
	(9, '2026-12-27 15:28:58.14624+00', 'deployer', 'UPLOAD', 'npm-hosted', 'upgrade-library', NULL, 742, '127.0.0.1', 'npm', NULL),
	(10, '2026-12-27 15:28:58.216453+00', 'deployer', 'DOWNLOAD', 'npm-hosted', 'upgrade-library', NULL, 1018, '127.0.0.1', 'npm', 9),
	(11, '2026-12-27 15:28:58.2919+00', 'deployer', 'UPLOAD', 'npm-hosted', '@upgrade/scoped', NULL, 726, '127.0.0.1', 'npm', NULL),
	(12, '2026-12-27 15:28:58.359732+00', 'deployer', 'DOWNLOAD', 'npm-hosted', '@upgrade/scoped', NULL, 630, '127.0.0.1', 'npm', 6),
	(13, '2026-12-27 15:28:58.446349+00', 'deployer', 'UPLOAD', 'pypi-hosted', '', NULL, 910, '127.0.0.1', 'pypi', NULL),
	(14, '2026-12-27 15:28:58.532449+00', 'deployer', 'UPLOAD', 'nuget-hosted', 'api/v2/package', NULL, 677, '127.0.0.1', 'nuget', NULL),
	(15, '2026-12-27 15:28:58.603403+00', 'deployer', 'UPLOAD', 'team-files', 'docs/every-byte.bin', NULL, 256, '127.0.0.1', 'raw', NULL),
	(16, '2026-12-27 15:28:58.671008+00', 'deployer', 'UPLOAD', 'raw-hosted', 'hello.txt', NULL, 30, '127.0.0.1', 'raw', NULL),
	(17, '2026-12-27 15:28:58.822184+00', 'deployer', 'UPLOAD', 'docker-hosted', 'v2/team/app/blobs/uploads/bce5da23-3e8e-4b54-bbe2-ae0cb8c462ff', NULL, 86, '127.0.0.1', 'docker', NULL),
	(18, '2026-12-27 15:28:58.978544+00', 'deployer', 'UPLOAD', 'docker-hosted', 'v2/team/app/blobs/uploads/06014f5c-f227-4430-a11a-7616ba7d0ed2', NULL, 108, '127.0.0.1', 'docker', NULL),
	(19, '2026-12-27 15:28:59.056974+00', 'deployer', 'UPLOAD', 'docker-hosted', 'v2/team/app/manifests/1.0', NULL, 439, '127.0.0.1', 'docker', NULL),
	(20, '2026-12-27 15:28:59.392629+00', 'deployer', 'PROXY_FETCH', 'maven-central', 'aopalliance/aopalliance/1.0/aopalliance-1.0.jar', 'https://repo1.maven.org/maven2/aopalliance/aopalliance/1.0/aopalliance-1.0.jar', 4467, '127.0.0.1', 'maven2', 11),
	(21, '2026-12-27 15:28:59.394984+00', 'deployer', 'DOWNLOAD', 'maven-central', 'aopalliance/aopalliance/1.0/aopalliance-1.0.jar', NULL, 4467, '127.0.0.1', 'maven2', 276),
	(22, '2026-12-27 15:28:59.524411+00', 'deployer', 'PROXY_FETCH', 'partner', 'aopalliance/aopalliance/1.0/aopalliance-1.0.jar', 'https://repo1.maven.org/maven2/aopalliance/aopalliance/1.0/aopalliance-1.0.jar', 4467, '127.0.0.1', 'maven2', 8),
	(23, '2026-12-27 15:28:59.525784+00', 'deployer', 'DOWNLOAD', 'partner', 'aopalliance/aopalliance/1.0/aopalliance-1.0.jar', NULL, 4467, '127.0.0.1', 'maven2', 70),
	(24, '2026-12-27 15:29:00.056093+00', 'admin', 'PROXY_FETCH', 'guarded', 'aopalliance/aopalliance/1.0/aopalliance-1.0.pom', 'https://repo1.maven.org/maven2/aopalliance/aopalliance/1.0/aopalliance-1.0.pom', 363, '127.0.0.1', 'maven2', 6),
	(25, '2026-12-27 15:29:06.619427+00', 'admin', 'DOWNLOAD', 'maven-releases', 'com/example/upgrade/library/1.0.0/library-1.0.0.jar', NULL, 266, '127.0.0.1', 'maven2', 5),
	(26, '2026-12-27 15:29:06.684526+00', 'admin', 'DOWNLOAD', 'maven-releases', 'com/example/upgrade/library/1.0.0/library-1.0.0.pom', NULL, 189, '127.0.0.1', 'maven2', 2),
	(27, '2026-12-27 15:29:06.746516+00', 'admin', 'DOWNLOAD', 'maven-snapshots', 'com/example/upgrade/library/1.1.0-SNAPSHOT/library-1.1.0-20260101.120000-1.jar', NULL, 275, '127.0.0.1', 'maven2', 3),
	(28, '2026-12-27 15:29:06.80937+00', 'admin', 'DOWNLOAD', 'maven-snapshots', 'com/example/upgrade/library/1.1.0-SNAPSHOT/library-1.1.0-20260101.120000-1.pom', NULL, 198, '127.0.0.1', 'maven2', 3),
	(29, '2026-12-27 15:29:06.873414+00', 'admin', 'DOWNLOAD', 'team-releases', 'com/example/upgrade/library/2.0.0/library-2.0.0.jar', NULL, 266, '127.0.0.1', 'maven2', 3),
	(30, '2026-12-27 15:29:06.937765+00', 'admin', 'DOWNLOAD', 'team-releases', 'com/example/upgrade/library/2.0.0/library-2.0.0.pom', NULL, 189, '127.0.0.1', 'maven2', 2),
	(31, '2026-12-27 15:29:07.00226+00', 'admin', 'DOWNLOAD', 'team-maven', 'com/example/upgrade/library/2.0.0/library-2.0.0.jar', NULL, 266, '127.0.0.1', 'maven2', 5),
	(32, '2026-12-27 15:29:07.06773+00', 'admin', 'DOWNLOAD', 'npm-hosted', '-/upgrade-library-1.0.0.tgz', NULL, 206, '127.0.0.1', 'npm', 2),
	(33, '2026-12-27 15:29:07.132791+00', 'admin', 'DOWNLOAD', 'npm-hosted', '-/upgrade-library-1.1.0.tgz', NULL, 206, '127.0.0.1', 'npm', 2),
	(34, '2026-12-27 15:29:07.196646+00', 'admin', 'DOWNLOAD', 'npm-hosted', '@upgrade/scoped/-/scoped-1.0.0.tgz', NULL, 206, '127.0.0.1', 'npm', 2),
	(35, '2026-12-27 15:29:07.260674+00', 'admin', 'DOWNLOAD', 'pypi-hosted', 'packages/upgrade_library-1.0.0-py3-none-any.whl', NULL, 367, '127.0.0.1', 'pypi', 2),
	(36, '2026-12-27 15:29:07.325337+00', 'admin', 'DOWNLOAD', 'nuget-hosted', 'v3-flatcontainer/upgrade.library/1.0.0/upgrade.library.1.0.0.nupkg', NULL, 507, '127.0.0.1', 'nuget', 3),
	(37, '2026-12-27 15:29:07.391859+00', 'admin', 'DOWNLOAD', 'team-files', 'docs/every-byte.bin', NULL, 256, '127.0.0.1', 'raw', 2),
	(38, '2026-12-27 15:29:07.454991+00', 'admin', 'DOWNLOAD', 'raw-hosted', 'hello.txt', NULL, 30, '127.0.0.1', 'raw', 3),
	(39, '2026-12-27 15:29:07.523959+00', 'admin', 'DOWNLOAD', 'docker-hosted', 'v2/team/app/blobs/sha256:519bbf4427ce65cd05f107f39ad9b781e44ef756339f8343303f898f41e110d0', NULL, 86, '127.0.0.1', 'docker', 8),
	(40, '2026-12-27 15:29:07.587916+00', 'admin', 'DOWNLOAD', 'docker-hosted', 'v2/team/app/blobs/sha256:505df69359d726fec83d6f5fad0ef76eb740d832869506f09bf50a0786dfb5cb', NULL, 108, '127.0.0.1', 'docker', 3),
	(41, '2026-12-27 15:29:07.651423+00', 'admin', 'DOWNLOAD', 'docker-hosted', 'v2/team/app/manifests/1.0', NULL, 439, '127.0.0.1', 'docker', 3),
	(42, '2026-12-27 15:29:07.713832+00', 'admin', 'DOWNLOAD', 'maven-central', 'aopalliance/aopalliance/1.0/aopalliance-1.0.jar', NULL, 4467, '127.0.0.1', 'maven2', 2),
	(43, '2026-12-27 15:29:07.783483+00', 'admin', 'DOWNLOAD', 'partner', 'aopalliance/aopalliance/1.0/aopalliance-1.0.jar', NULL, 4467, '127.0.0.1', 'maven2', 2);


--
-- Data for Name: blob_stores; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.blob_stores VALUES
	('default', 'file', '{"path": "data/blobs/default"}', 'STARTED', '2026-12-27 15:28:53.485765+00', '2026-12-27 15:28:53.485765+00'),
	('maven-releases', 'File', '{"path": "data/blobs/maven-releases"}', 'STARTED', '2026-12-27 15:28:55.685498+00', '2026-12-27 15:28:55.685498+00'),
	('maven-snapshots', 'File', '{"path": "data/blobs/maven-snapshots"}', 'STARTED', '2026-12-27 15:28:55.699669+00', '2026-12-27 15:28:55.699669+00'),
	('maven-central', 'File', '{"path": "data/blobs/maven-central"}', 'STARTED', '2026-12-27 15:28:55.701563+00', '2026-12-27 15:28:55.701563+00'),
	('maven-public', 'File', '{"path": "data/blobs/maven-public"}', 'STARTED', '2026-12-27 15:28:55.703307+00', '2026-12-27 15:28:55.703307+00'),
	('npm-hosted', 'File', '{"path": "data/blobs/npm-hosted"}', 'STARTED', '2026-12-27 15:28:55.720091+00', '2026-12-27 15:28:55.720091+00'),
	('npm-proxy', 'File', '{"path": "data/blobs/npm-proxy"}', 'STARTED', '2026-12-27 15:28:55.721973+00', '2026-12-27 15:28:55.721973+00'),
	('npm-public', 'File', '{"path": "data/blobs/npm-public"}', 'STARTED', '2026-12-27 15:28:55.723709+00', '2026-12-27 15:28:55.723709+00'),
	('pypi-hosted', 'File', '{"path": "data/blobs/pypi-hosted"}', 'STARTED', '2026-12-27 15:28:55.728312+00', '2026-12-27 15:28:55.728312+00'),
	('pypi-proxy', 'File', '{"path": "data/blobs/pypi-proxy"}', 'STARTED', '2026-12-27 15:28:55.729916+00', '2026-12-27 15:28:55.729916+00'),
	('pypi-public', 'File', '{"path": "data/blobs/pypi-public"}', 'STARTED', '2026-12-27 15:28:55.731459+00', '2026-12-27 15:28:55.731459+00'),
	('nuget-hosted', 'File', '{"path": "data/blobs/nuget-hosted"}', 'STARTED', '2026-12-27 15:28:55.735145+00', '2026-12-27 15:28:55.735145+00'),
	('nuget-proxy', 'File', '{"path": "data/blobs/nuget-proxy"}', 'STARTED', '2026-12-27 15:28:55.73671+00', '2026-12-27 15:28:55.73671+00'),
	('nuget-public', 'File', '{"path": "data/blobs/nuget-public"}', 'STARTED', '2026-12-27 15:28:55.738173+00', '2026-12-27 15:28:55.738173+00'),
	('raw-hosted', 'File', '{"path": "data/blobs/raw-hosted"}', 'STARTED', '2026-12-27 15:28:55.741856+00', '2026-12-27 15:28:55.741856+00'),
	('docker-hosted', 'File', '{"path": "data/blobs/docker-hosted"}', 'STARTED', '2026-12-27 15:28:55.743379+00', '2026-12-27 15:28:55.743379+00'),
	('docker-hub-proxy', 'File', '{"path": "data/blobs/docker-hub-proxy"}', 'STARTED', '2026-12-27 15:28:55.744793+00', '2026-12-27 15:28:55.744793+00'),
	('docker-public', 'File', '{"path": "data/blobs/docker-public"}', 'STARTED', '2026-12-27 15:28:55.746469+00', '2026-12-27 15:28:55.746469+00'),
	('team', 'File', '{"path": "data/blobs/team"}', 'STARTED', '2026-12-27 15:28:57.093989+00', '2026-12-27 15:28:57.093989+00');


--
-- Data for Name: cleanup_policies; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.cleanup_policies VALUES
	('old-snapshots', 'maven2', 'Upgrade test', '{"lastDownloadedDays": 30}', '2026-12-27 15:29:00.322787+00');


--
-- Data for Name: components; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.components VALUES
	('50ca7cb2-5bb3-48a7-8e5e-864a9506e4c8', '34e73ff2-58d0-4d31-a44f-1138b215d590', 'maven2', 'com.example.upgrade', 'library', '1.0.0', '{}', '2026-12-27 15:28:57.53747+00', '2026-12-27 15:28:57.53747+00'),
	('dcca0cbe-c8b1-4da5-bb70-772caa0812b9', '0748dfc8-23f7-462b-9a5c-67d94d0c45eb', 'maven2', 'com.example.upgrade', 'library', '1.1.0-SNAPSHOT', '{}', '2026-12-27 15:28:57.686892+00', '2026-12-27 15:28:57.686892+00'),
	('d5441149-ac20-4729-ba89-51ad0cbfd31d', '48d78e8c-dbc8-4f4b-a82a-a08b2ddf1367', 'maven2', 'com.example.upgrade', 'library', '2.0.0', '{}', '2026-12-27 15:28:57.826115+00', '2026-12-27 15:28:57.826115+00'),
	('1a9634b8-eec8-419f-901c-ef5d0c7b34d3', '2016a1f7-6613-4c97-b5c3-4120356bdec2', 'npm', NULL, 'upgrade-library', '1.0.0', '{"manifest": {"main": "index.js", "name": "upgrade-library", "version": "1.0.0"}}', '2026-12-27 15:28:57.978803+00', '2026-12-27 15:28:57.983552+00'),
	('2f8c3d29-7f4a-4b1e-b139-301067c51e1d', '2016a1f7-6613-4c97-b5c3-4120356bdec2', 'npm', NULL, 'upgrade-library', '1.1.0', '{"manifest": {"main": "index.js", "name": "upgrade-library", "version": "1.1.0"}}', '2026-12-27 15:28:58.138532+00', '2026-12-27 15:28:58.140107+00'),
	('b3dbd172-08e8-44ae-9f8c-dde053e9bb98', '2016a1f7-6613-4c97-b5c3-4120356bdec2', 'npm', '@upgrade', 'scoped', '1.0.0', '{"manifest": {"main": "index.js", "name": "@upgrade/scoped", "version": "1.0.0"}}', '2026-12-27 15:28:58.286629+00', '2026-12-27 15:28:58.288038+00'),
	('5d2064ef-59ec-4e1f-bdf9-ee167afdde3c', 'edf1ffc0-12c6-4bff-a5e9-e888d70d901d', 'pypi', NULL, 'upgrade-library', '1.0.0', '{}', '2026-12-27 15:28:58.443842+00', '2026-12-27 15:28:58.443842+00'),
	('59a9228c-0b34-4f85-8f93-e220ea1995aa', '7a5bfd49-52c5-499b-bc36-74874b3aea58', 'nuget', NULL, 'upgrade.library', '1.0.0', '{"authors": "upgrade-test", "originalId": "Upgrade.Library", "description": "Upgrade test", "dependencies": "[]", "originalVersion": "1.0.0"}', '2026-12-27 15:28:58.522771+00', '2026-12-27 15:28:58.525608+00'),
	('2a823fb5-715c-4785-b228-9ef501777b2b', 'e549e8df-7255-49b7-b787-3f8c6c7f0f17', 'raw', 'docs', 'every-byte.bin', '1', '{}', '2026-12-27 15:28:58.601971+00', '2026-12-27 15:28:58.601971+00'),
	('aea92a32-153b-479d-a785-147e78a5092d', '8f418ab1-767b-48ad-9e55-ee825799c51f', 'raw', NULL, 'hello.txt', '1', '{}', '2026-12-27 15:28:58.667727+00', '2026-12-27 15:28:58.667727+00'),
	('775548e7-6ad5-4b1f-92f7-689d0321bca0', '15465c18-ab24-4c55-8e95-82e1f28b15d4', 'docker', 'team', 'app', '1.0', '{}', '2026-12-27 15:28:59.056071+00', '2026-12-27 15:28:59.056071+00'),
	('4036e044-dfe7-4911-9677-f1dc6cae8891', '6d66d64c-50db-4b45-a8e9-607b59bc4e86', 'maven2', 'aopalliance', 'aopalliance', '1.0', '{}', '2026-12-27 15:28:59.388486+00', '2026-12-27 15:28:59.388486+00'),
	('746630b0-270b-460b-a697-3b9003b68a1e', 'dcdcd031-f9ab-4c5f-909e-e90ce14dbb7d', 'maven2', 'aopalliance', 'aopalliance', '1.0', '{}', '2026-12-27 15:28:59.521081+00', '2026-12-27 15:28:59.521081+00'),
	('3ec441f6-fca4-491f-81a1-e7b3fac7ca06', '226e6d6e-2239-470e-acfe-236f19edad64', 'maven2', 'aopalliance', 'aopalliance', '1.0', '{}', '2026-12-27 15:29:00.053521+00', '2026-12-27 15:29:00.053521+00');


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
	('pkg:maven/aopalliance/aopalliance@1.0', 'maven', 'UNKNOWN', NULL, '{}', NULL, NULL, NULL, 0, NULL, '2026-12-27 15:29:00.071144+00', '2026-12-27 15:29:00.071145+00');


--
-- Data for Name: firewall_enforcement_settings; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.firewall_enforcement_settings VALUES
	(1, true, true, '2026-12-27 15:28:59.927589+00', '2026-12-27 15:28:59.92759+00', 'admin');


--
-- Data for Name: firewall_exemption; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: firewall_policy; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.firewall_policy VALUES
	('d1641074-bbda-47c2-b492-ca24130ca1c5', 'Default', 'Blocks components with a critical advisory (CVSS >= 9.0) and components flagged as malicious. Applies to repositories in QUARANTINE mode while firewall enforcement is switched on.', true, '2026-12-27 15:28:53.546377+00', 'system'),
	('96f3b4a0-5a70-4f0c-bb10-983b7cf96fc0', 'Nothing unknown', 'Upgrade test', false, '2026-12-27 15:28:59.629059+00', 'admin');


--
-- Data for Name: firewall_policy_rule; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.firewall_policy_rule VALUES
	('c00336fe-1d07-42cc-8bc0-986730629f19', 'd1641074-bbda-47c2-b492-ca24130ca1c5', 'CVSS_THRESHOLD', 'BLOCK', '{"minScore": 9.0}', true),
	('bff7cb86-d7e9-40e8-be7f-6fe7fcb2403f', 'd1641074-bbda-47c2-b492-ca24130ca1c5', 'KNOWN_MALICIOUS', 'BLOCK', '{}', true),
	('eb67e44f-3ff1-45b0-b4a8-1f54204d08a6', '96f3b4a0-5a70-4f0c-bb10-983b7cf96fc0', 'UNKNOWN_COMPONENT', 'BLOCK', '{}', true),
	('f5727cc0-b5c3-48f3-9aa9-6143a038c7a1', '96f3b4a0-5a70-4f0c-bb10-983b7cf96fc0', 'CVSS_THRESHOLD', 'WARN', '{"minScore": 7.5}', false);


--
-- Data for Name: firewall_quarantine; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.firewall_quarantine VALUES
	('3145a47d-ff39-4845-8860-07f4a45ff567', '226e6d6e-2239-470e-acfe-236f19edad64', 'guarded', 'pkg:maven/aopalliance/aopalliance@1.0', NULL, 'aopalliance/aopalliance/1.0/aopalliance-1.0.pom', NULL, 'QUARANTINED', 'UNKNOWN_COMPONENT', NULL, '96f3b4a0-5a70-4f0c-bb10-983b7cf96fc0', '{"path": "aopalliance/aopalliance/1.0/aopalliance-1.0.pom", "rules": [{"action": "BLOCK", "reason": "no advisory source has any entry for pkg:maven/aopalliance/aopalliance@1.0", "ruleType": "UNKNOWN_COMPONENT"}], "outcome": "CLEAN", "request": {"user": "admin", "method": "GET", "clientIp": "127.0.0.1"}, "policyName": "Nothing unknown", "componentKey": "pkg:maven/aopalliance/aopalliance@1.0", "decisionReason": "QUARANTINED"}', '2026-12-27 15:29:00.082549+00', '2026-12-27 15:29:07.848409+00', 2, NULL, '2026-12-27 15:29:00.082549+00', NULL, NULL, NULL, NULL, '2026-12-27 15:29:00.082549+00', '2026-12-27 15:29:00.082549+00');


--
-- Data for Name: firewall_repository_config; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.firewall_repository_config VALUES
	('226e6d6e-2239-470e-acfe-236f19edad64', 'QUARANTINE', '96f3b4a0-5a70-4f0c-bb10-983b7cf96fc0', 'FAIL_CLOSED', '2026-12-27 15:28:59.784599+00', '2026-12-27 15:28:59.860252+00');


--
-- Data for Name: firewall_violation; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.firewall_violation VALUES
	(1, '226e6d6e-2239-470e-acfe-236f19edad64', 'guarded', 'pkg:maven/aopalliance/aopalliance@1.0', '96f3b4a0-5a70-4f0c-bb10-983b7cf96fc0', 'UNKNOWN_COMPONENT', 'BLOCK', '{}', '2026-12-27 15:29:00.088891+00', '{"ip": "127.0.0.1", "mode": "QUARANTINE", "path": "aopalliance/aopalliance/1.0/aopalliance-1.0.pom", "rule": "UNKNOWN_COMPONENT", "user": "admin", "phase": "enforcement", "method": "GET", "policy": "Nothing unknown", "blocked": true, "sources": [], "decision": "QUARANTINED", "enforced": true, "exempted": false, "failMode": "FAIL_CLOSED", "findings": [], "undecided": false, "confidence": null, "modeSource": "repository-config", "ruleAction": "BLOCK", "ruleReason": "no advisory source has any entry for pkg:maven/aopalliance/aopalliance@1.0", "preExisting": false, "quarantined": true, "findingCount": 0, "quarantineId": "3145a47d-ff39-4845-8860-07f4a45ff567", "failModeApplied": false, "assignedPolicyId": "96f3b4a0-5a70-4f0c-bb10-983b7cf96fc0", "nextEvaluationAt": "2026-12-27T15:29:00.082549Z", "quarantineReason": "UNKNOWN_COMPONENT", "enforcementDeferred": false}');


--
-- Data for Name: flyway_schema_history; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.flyway_schema_history VALUES
	(1, '1', 'initial schema', 'SQL', 'V1__initial_schema.sql', -408607876, 'megarepo', '2026-12-27 16:28:53.45252', 20, true),
	(2, '2', 'seed default data', 'SQL', 'V2__seed_default_data.sql', 1848789643, 'megarepo', '2026-12-27 16:28:53.483432', 2, true),
	(3, '3', 'fix admin password', 'SQL', 'V3__fix_admin_password.sql', 205642938, 'megarepo', '2026-12-27 16:28:53.489199', 1, true),
	(4, '4', 'audit log', 'SQL', 'V4__audit_log.sql', 2060672486, 'megarepo', '2026-12-27 16:28:53.491948', 3, true),
	(5, '5', 'ldap servers', 'SQL', 'V5__ldap_servers.sql', -1898986587, 'megarepo', '2026-12-27 16:28:53.497243', 2, true),
	(6, '6', 'ssl certificates', 'SQL', 'V6__ssl_certificates.sql', 1908406901, 'megarepo', '2026-12-27 16:28:53.501492', 1, true),
	(7, '7', 'add nx viewer role', 'SQL', 'V7__add_nx_viewer_role.sql', -292269773, 'megarepo', '2026-12-27 16:28:53.504021', 0, true),
	(8, '8', 'nvd firewall', 'SQL', 'V8__nvd_firewall.sql', 1546130384, 'megarepo', '2026-12-27 16:28:53.506231', 8, true),
	(9, '9', 'fix maven format string', 'SQL', 'V9__fix_maven_format_string.sql', 1148310618, 'megarepo', '2026-12-27 16:28:53.516649', 1, true),
	(10, '10', 'outbound proxy settings', 'SQL', 'V10__outbound_proxy_settings.sql', 1126607902, 'megarepo', '2026-12-27 16:28:53.520188', 1, true),
	(11, '11', 'firewall policies', 'SQL', 'V11__firewall_policies.sql', -180926744, 'megarepo', '2026-12-27 16:28:53.523113', 4, true),
	(12, '12', 'firewall advisories', 'SQL', 'V12__firewall_advisories.sql', -801022850, 'megarepo', '2026-12-27 16:28:53.529871', 3, true),
	(13, '13', 'firewall violations', 'SQL', 'V13__firewall_violations.sql', 906803202, 'megarepo', '2026-12-27 16:28:53.53543', 2, true),
	(14, '14', 'advisory affected name index', 'SQL', 'V14__advisory_affected_name_index.sql', 1891181663, 'megarepo', '2026-12-27 16:28:53.540123', 1, true),
	(15, '15', 'advisory sync task', 'SQL', 'V15__advisory_sync_task.sql', 1468125406, 'megarepo', '2026-12-27 16:28:53.5431', 0, true),
	(16, '16', 'firewall enforcement', 'SQL', 'V16__firewall_enforcement.sql', 2113978701, 'megarepo', '2026-12-27 16:28:53.545275', 2, true),
	(17, '17', 'firewall quarantine exemptions', 'SQL', 'V17__firewall_quarantine_exemptions.sql', -447660537, 'megarepo', '2026-12-27 16:28:53.54966', 6, true),
	(18, '18', 'firewall migrate nvd whitelist', 'SQL', 'V18__firewall_migrate_nvd_whitelist.sql', -478895288, 'megarepo', '2026-12-27 16:28:53.558228', 1, true),
	(19, '19', 'firewall phase2 tasks', 'SQL', 'V19__firewall_phase2_tasks.sql', -1291781987, 'megarepo', '2026-12-27 16:28:53.561195', 1, true),
	(20, '20', 'instance secrets', 'SQL', 'V20__instance_secrets.sql', 101653990, 'megarepo', '2026-12-27 16:28:53.564453', 1, true),
	(21, '21', 'retire published passwords', 'SQL', 'V21__retire_published_passwords.sql', -1944279160, 'megarepo', '2026-12-27 16:28:53.567585', 0, true),
	(22, '22', 'unique component coordinates', 'SQL', 'V22__unique_component_coordinates.sql', 1454173432, 'megarepo', '2026-12-27 16:28:53.569877', 3, true),
	(23, '23', 'npm dist tags and write policy', 'SQL', 'V23__npm_dist_tags_and_write_policy.sql', 1036215158, 'megarepo', '2026-12-27 16:28:53.575126', 1, true),
	(24, '24', 'background tasks audit retention user status', 'SQL', 'V24__background_tasks_audit_retention_user_status.sql', 373367228, 'megarepo', '2026-12-27 16:28:53.578187', 1, true);


--
-- Data for Name: group_members; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.group_members VALUES
	('809a0a7e-61f9-4337-b5aa-0e2d5f12afc0', '34e73ff2-58d0-4d31-a44f-1138b215d590', 0),
	('809a0a7e-61f9-4337-b5aa-0e2d5f12afc0', '0748dfc8-23f7-462b-9a5c-67d94d0c45eb', 1),
	('809a0a7e-61f9-4337-b5aa-0e2d5f12afc0', '6d66d64c-50db-4b45-a8e9-607b59bc4e86', 2),
	('ab790bab-5f9e-4aeb-ad40-a231ab3800ea', '2016a1f7-6613-4c97-b5c3-4120356bdec2', 0),
	('ab790bab-5f9e-4aeb-ad40-a231ab3800ea', '26e37734-8525-4a5e-a4f4-d46dc0a1e028', 1),
	('1213b117-27fc-41ce-b85d-2d31bf677a8c', 'edf1ffc0-12c6-4bff-a5e9-e888d70d901d', 0),
	('1213b117-27fc-41ce-b85d-2d31bf677a8c', '0e74d8b5-b082-487d-b3f0-cb6e4ea20165', 1),
	('03051bf1-abde-4a13-a57a-6147a1375d49', '7a5bfd49-52c5-499b-bc36-74874b3aea58', 0),
	('03051bf1-abde-4a13-a57a-6147a1375d49', '0d83c991-eb24-495c-9e75-69dc5fa9cf89', 1),
	('92f3ca80-8941-4245-b8c6-3cd913c4163e', '15465c18-ab24-4c55-8e95-82e1f28b15d4', 0),
	('92f3ca80-8941-4245-b8c6-3cd913c4163e', '07f1fba6-f341-48e2-be7f-5b24171d80e6', 1),
	('4e346818-15e3-4932-99b9-aa0785afaaee', '48d78e8c-dbc8-4f4b-a82a-a08b2ddf1367', 0),
	('4e346818-15e3-4932-99b9-aa0785afaaee', '6d66d64c-50db-4b45-a8e9-607b59bc4e86', 1);


--
-- Data for Name: instance_secrets; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.instance_secrets VALUES
	('jwt-signing-secret', 'IoHqHymuQYyvdEqH0fH9dqf4-cJ8gAJJIKGStWUvYqRRy_D0HFnt-rwl3IGNmQ-J', '2026-12-27 15:28:54.602129+00'),
	('initial-admin-password-hash', '$2a$10$a2pdwGCcS8eD1Xpc3U5go.kEaMqHqRno5bTQtLU76Pow.Vfy0a/12', '2026-12-27 15:28:55.533966+00');


--
-- Data for Name: ldap_servers; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.ldap_servers VALUES
	('ba8d6aba-11e5-4196-80d1-8e93dea3613c', 'directory', 1, 'ldaps', 'ldap.example.com', 636, 'dc=example,dc=com', 'SIMPLE', 'cn=upgrade-test', 'upgrade-test-ldap', 5, 0, 0, 'ou=people', true, 'inetOrgPerson', 'uid', 'cn', 'mail', false, 'STATIC', NULL, false, NULL, NULL, NULL, NULL, NULL, false, '2026-12-27 15:29:00.467411+00', '2026-12-27 15:29:00.467411+00');


--
-- Data for Name: negative_cache; Type: TABLE DATA; Schema: public; Owner: -
--



--
-- Data for Name: npm_dist_tags; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.npm_dist_tags VALUES
	('2016a1f7-6613-4c97-b5c3-4120356bdec2', 'upgrade-library', 'latest', '2f8c3d29-7f4a-4b1e-b139-301067c51e1d', '2026-12-27 15:28:58.1457+00'),
	('2016a1f7-6613-4c97-b5c3-4120356bdec2', '@upgrade/scoped', 'latest', 'b3dbd172-08e8-44ae-9f8c-dde053e9bb98', '2026-12-27 15:28:58.291445+00');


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
	('nx-all', 'wildcard', 'All permissions', true, '{"pattern": "nexus:*"}', '2026-12-27 15:28:53.485765+00'),
	('nx-repository-view-*-*-*', 'repository-view', 'All repository view permissions', true, '{"format": "*", "actions": "*", "repository": "*"}', '2026-12-27 15:28:53.485765+00'),
	('nx-repository-admin-*-*-*', 'repository-admin', 'All repository admin permissions', true, '{"format": "*", "actions": "*", "repository": "*"}', '2026-12-27 15:28:53.485765+00'),
	('nx-blobstores-all', 'application', 'All blob store permissions', true, '{"domain": "blobstores", "actions": "*"}', '2026-12-27 15:28:53.485765+00'),
	('nx-users-all', 'application', 'All user permissions', true, '{"domain": "users", "actions": "*"}', '2026-12-27 15:28:53.485765+00'),
	('nx-roles-all', 'application', 'All role permissions', true, '{"domain": "roles", "actions": "*"}', '2026-12-27 15:28:53.485765+00'),
	('nx-repository-view-*-*-browse', 'repository-view', 'Browse all repositories', true, '{"format": "*", "actions": "browse", "repository": "*"}', '2026-12-27 15:28:53.485765+00'),
	('nx-repository-view-*-*-read', 'repository-view', 'Read all repositories', true, '{"format": "*", "actions": "read", "repository": "*"}', '2026-12-27 15:28:53.485765+00');


--
-- Data for Name: repositories; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.repositories VALUES
	('34e73ff2-58d0-4d31-a44f-1138b215d590', 'maven-releases', 'maven2', 'HOSTED', true, 'maven-releases', '{"storage": {"writePolicy": "ALLOW_ONCE"}}', '2026-12-27 15:28:55.697101+00', '2026-12-27 15:28:55.697101+00'),
	('0748dfc8-23f7-462b-9a5c-67d94d0c45eb', 'maven-snapshots', 'maven2', 'HOSTED', true, 'maven-snapshots', '{"storage": {"writePolicy": "ALLOW"}}', '2026-12-27 15:28:55.700642+00', '2026-12-27 15:28:55.700642+00'),
	('6d66d64c-50db-4b45-a8e9-607b59bc4e86', 'maven-central', 'maven2', 'PROXY', true, 'maven-central', '{"proxy": {"remoteUrl": "https://repo1.maven.org/maven2/"}}', '2026-12-27 15:28:55.702415+00', '2026-12-27 15:28:55.702415+00'),
	('809a0a7e-61f9-4337-b5aa-0e2d5f12afc0', 'maven-public', 'maven2', 'GROUP', true, 'maven-public', '{"group": {"memberNames": ["maven-releases", "maven-snapshots", "maven-central"]}}', '2026-12-27 15:28:55.704239+00', '2026-12-27 15:28:55.704239+00'),
	('2016a1f7-6613-4c97-b5c3-4120356bdec2', 'npm-hosted', 'npm', 'HOSTED', true, 'npm-hosted', '{"storage": {"writePolicy": "ALLOW_ONCE"}}', '2026-12-27 15:28:55.721115+00', '2026-12-27 15:28:55.721115+00'),
	('26e37734-8525-4a5e-a4f4-d46dc0a1e028', 'npm-proxy', 'npm', 'PROXY', true, 'npm-proxy', '{"proxy": {"remoteUrl": "https://registry.npmjs.org/"}}', '2026-12-27 15:28:55.722817+00', '2026-12-27 15:28:55.722817+00'),
	('ab790bab-5f9e-4aeb-ad40-a231ab3800ea', 'npm-public', 'npm', 'GROUP', true, 'npm-public', '{"group": {"memberNames": ["npm-hosted", "npm-proxy"]}}', '2026-12-27 15:28:55.724531+00', '2026-12-27 15:28:55.724531+00'),
	('edf1ffc0-12c6-4bff-a5e9-e888d70d901d', 'pypi-hosted', 'pypi', 'HOSTED', true, 'pypi-hosted', '{"storage": {"writePolicy": "ALLOW_ONCE"}}', '2026-12-27 15:28:55.729158+00', '2026-12-27 15:28:55.729158+00'),
	('0e74d8b5-b082-487d-b3f0-cb6e4ea20165', 'pypi-proxy', 'pypi', 'PROXY', true, 'pypi-proxy', '{"proxy": {"remoteUrl": "https://pypi.org/simple/"}}', '2026-12-27 15:28:55.730699+00', '2026-12-27 15:28:55.730699+00'),
	('1213b117-27fc-41ce-b85d-2d31bf677a8c', 'pypi-public', 'pypi', 'GROUP', true, 'pypi-public', '{"group": {"memberNames": ["pypi-hosted", "pypi-proxy"]}}', '2026-12-27 15:28:55.732311+00', '2026-12-27 15:28:55.732311+00'),
	('7a5bfd49-52c5-499b-bc36-74874b3aea58', 'nuget-hosted', 'nuget', 'HOSTED', true, 'nuget-hosted', '{"storage": {"writePolicy": "ALLOW_ONCE"}}', '2026-12-27 15:28:55.735923+00', '2026-12-27 15:28:55.735923+00'),
	('0d83c991-eb24-495c-9e75-69dc5fa9cf89', 'nuget-proxy', 'nuget', 'PROXY', true, 'nuget-proxy', '{"proxy": {"remoteUrl": "https://api.nuget.org/v3/index.json"}}', '2026-12-27 15:28:55.737462+00', '2026-12-27 15:28:55.737462+00'),
	('03051bf1-abde-4a13-a57a-6147a1375d49', 'nuget-public', 'nuget', 'GROUP', true, 'nuget-public', '{"group": {"memberNames": ["nuget-hosted", "nuget-proxy"]}}', '2026-12-27 15:28:55.738916+00', '2026-12-27 15:28:55.738916+00'),
	('8f418ab1-767b-48ad-9e55-ee825799c51f', 'raw-hosted', 'raw', 'HOSTED', true, 'raw-hosted', '{"storage": {"writePolicy": "ALLOW"}}', '2026-12-27 15:28:55.742625+00', '2026-12-27 15:28:55.742625+00'),
	('15465c18-ab24-4c55-8e95-82e1f28b15d4', 'docker-hosted', 'docker', 'HOSTED', true, 'docker-hosted', '{"storage": {"writePolicy": "ALLOW"}}', '2026-12-27 15:28:55.744092+00', '2026-12-27 15:28:55.744092+00'),
	('07f1fba6-f341-48e2-be7f-5b24171d80e6', 'docker-hub-proxy', 'docker', 'PROXY', true, 'docker-hub-proxy', '{"proxy": {"remoteUrl": "https://registry-1.docker.io/"}}', '2026-12-27 15:28:55.745697+00', '2026-12-27 15:28:55.745697+00'),
	('92f3ca80-8941-4245-b8c6-3cd913c4163e', 'docker-public', 'docker', 'GROUP', true, 'docker-public', '{"group": {"memberNames": ["docker-hosted", "docker-hub-proxy"]}}', '2026-12-27 15:28:55.747174+00', '2026-12-27 15:28:55.747174+00'),
	('e549e8df-7255-49b7-b787-3f8c6c7f0f17', 'team-files', 'raw', 'HOSTED', true, 'team', '{"storage": {"writePolicy": "ALLOW"}}', '2026-12-27 15:28:57.169092+00', '2026-12-27 15:28:57.169092+00'),
	('48d78e8c-dbc8-4f4b-a82a-a08b2ddf1367', 'team-releases', 'maven2', 'HOSTED', true, 'team', '{"storage": {"writePolicy": "ALLOW_ONCE"}}', '2026-12-27 15:28:57.240109+00', '2026-12-27 15:28:57.240109+00'),
	('dcdcd031-f9ab-4c5f-909e-e90ce14dbb7d', 'partner', 'maven2', 'PROXY', true, 'team', '{"proxy": {"password": "upgrade-test-upstream", "username": "upgrade-test", "remoteUrl": "https://repo1.maven.org/maven2/"}}', '2026-12-27 15:28:57.312081+00', '2026-12-27 15:28:57.312081+00'),
	('226e6d6e-2239-470e-acfe-236f19edad64', 'guarded', 'maven2', 'PROXY', true, 'team', '{"proxy": {"remoteUrl": "https://repo1.maven.org/maven2/"}}', '2026-12-27 15:28:57.382018+00', '2026-12-27 15:28:57.382018+00'),
	('4e346818-15e3-4932-99b9-aa0785afaaee', 'team-maven', 'maven2', 'GROUP', true, 'team', '{"group": {"memberNames": ["team-releases", "maven-central"]}}', '2026-12-27 15:28:57.447299+00', '2026-12-27 15:28:57.447299+00');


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
	('nx-admin', 'nx-admin', 'Administrator Role', 'default', true, '2026-12-27 15:28:53.485765+00', '2026-12-27 15:28:53.485765+00'),
	('nx-anonymous', 'nx-anonymous', 'Anonymous Role', 'default', true, '2026-12-27 15:28:53.485765+00', '2026-12-27 15:28:53.485765+00'),
	('nx-viewer', 'nx-viewer', 'Read-only viewer role (default for LDAP users)', 'default', true, '2026-12-27 15:28:53.504659+00', '2026-12-27 15:28:53.504659+00'),
	('team-deployer', 'Team deployer', 'May publish', 'default', false, '2026-12-27 15:28:56.587769+00', '2026-12-27 15:28:56.587769+00');


--
-- Data for Name: routing_rules; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.routing_rules VALUES
	('no-internal', 'Upgrade test', 'BLOCK', '{"patterns": ["^com/example/.*"]}', '2026-12-27 15:29:00.390978+00');


--
-- Data for Name: scheduled_tasks; Type: TABLE DATA; Schema: public; Owner: -
--

INSERT INTO public.scheduled_tasks VALUES
	('1c823159-be1d-4f9c-93af-5ef7b5216342', 'Advisory sync (repository firewall)', 'security.advisory.sync', '0 30 2 * * ?', '{}', true, 'WAITING', NULL, NULL, '2026-12-27 16:28:53.54379+00', NULL, '2026-12-27 15:28:53.54379+00', NULL, NULL),
	('dda7d859-bd91-4877-809b-30eaec7de6f3', 'Firewall quarantine re-evaluation', 'security.firewall.quarantine.reevaluate', '0 */15 * * * ?', '{}', true, 'WAITING', NULL, NULL, '2026-12-27 15:43:53.56259+00', NULL, '2026-12-27 15:28:53.56259+00', NULL, NULL),
	('4e659c32-0cb3-47b0-a1f6-2d73d0816f1d', 'Firewall exemption expiry', 'security.firewall.exemption.expiry', '0 0 6 * * ?', '{}', true, 'WAITING', NULL, NULL, '2026-12-27 17:28:53.56259+00', NULL, '2026-12-27 15:28:53.56259+00', NULL, NULL),
	('8ad4d894-ca51-4f2a-a585-1f74ccca14c4', 'Firewall component facts resolution', 'security.firewall.facts.resolve', '0 3/10 * * * ?', '{}', true, 'WAITING', NULL, NULL, '2026-12-27 15:48:53.56259+00', NULL, '2026-12-27 15:28:53.56259+00', NULL, NULL),
	('8f831546-ef15-43dc-a8be-eea9561d6ce3', 'Purge old audit log entries', 'audit.purge', '0 0 4 * * ?', '{}', true, 'WAITING', NULL, NULL, '2026-12-28 15:28:53.578883+00', NULL, '2026-12-27 15:28:53.578883+00', NULL, NULL),
	('dbd9af70-40ee-499c-8c39-c126b0241392', 'Cleanup repositories', 'repository.cleanup', '0 0 1 * * ?', '{}', true, 'WAITING', NULL, NULL, '2026-12-28 01:00:00+00', NULL, '2026-12-27 15:28:53.485765+00', NULL, NULL),
	('bd3e1cc6-75a8-4edd-9d7b-e99ef87c1afd', 'Compact blob store', 'blobstore.compact', '0 0 2 * * ?', '{"blobStoreName": "default"}', true, 'WAITING', NULL, NULL, '2026-12-28 02:00:00+00', NULL, '2026-12-27 15:28:53.485765+00', NULL, NULL),
	('9343a78a-726d-47e4-a095-d97c8a1819f8', 'Purge negative cache', 'proxy.negative-cache.purge', '0 */15 * * * ?', '{}', true, 'WAITING', NULL, NULL, '2026-12-27 15:30:00+00', NULL, '2026-12-27 15:28:53.485765+00', NULL, NULL),
	('1a801536-2769-43a0-b092-73c4e5ceb579', 'NVD firewall sync', 'security.nvd.sync', '0 0 3 * * ?', '{}', true, 'WAITING', NULL, NULL, '2026-12-28 03:00:00+00', NULL, '2026-12-27 15:28:53.50783+00', NULL, NULL);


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
	('anonymous', 'Anonymous', 'User', 'anonymous@example.com', '!no-password', 'ACTIVE', 'default', '2026-12-27 15:28:53.485765+00', '2026-12-27 15:28:53.56835+00'),
	('admin', 'Administrator', '', 'admin@example.com', '$2a$10$7q2jShB0cLe3MLZk/H9uPuHdwFYfSvqKli18AXcctu0NOaH/bpluy', 'ACTIVE', 'default', '2026-12-27 15:28:53.485765+00', '2026-12-27 15:28:56.452521+00'),
	('deployer', 'Upgrade', 'Test', 'deployer@example.com', '$2a$10$K3BWfuTjw1ANBMnPBQ0hHea/SIE5dgV3zfpebCUhIX/ZrnerUEraa', 'ACTIVE', 'default', '2026-12-27 15:28:56.760963+00', '2026-12-27 15:28:56.760963+00'),
	('former-colleague', 'Upgrade', 'Test', 'former-colleague@example.com', '$2a$10$7CSUgMTLzmW9uwc3/5kELeJIGQJ10vnToLrtkieJCdZ79uqriQWiS', 'DISABLED', 'default', '2026-12-27 15:28:56.957791+00', '2026-12-27 15:28:57.021935+00');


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


