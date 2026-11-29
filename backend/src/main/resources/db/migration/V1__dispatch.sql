create table users (
    username varchar(64) primary key,
    password_hash varchar(100) not null
);

create table roles (name varchar(24) primary key);
insert into roles values ('ADMIN'), ('DEVELOPER'), ('VIEWER');
create table user_roles (
    username varchar(64) references users on delete cascade,
    role varchar(24) references roles,
    primary key (username, role)
);

create table workers (
    id uuid primary key,
    host varchar(100) not null,
    concurrency integer not null check (concurrency between 1 and 64),
    available integer not null check (available >= 0 and available <= concurrency),
    status varchar(16) not null check (status in ('ACTIVE','DRAINING','OFFLINE')),
    started_at timestamptz not null default now(),
    heartbeat_at timestamptz not null default now()
);
create index workers_heartbeat_idx on workers (heartbeat_at) where status = 'ACTIVE';
create table worker_heartbeats (
    worker_id uuid references workers on delete cascade,
    minute timestamptz,
    available integer not null check (available >= 0),
    primary key (worker_id, minute)
);
create index heartbeats_retention_idx on worker_heartbeats (minute);

create table workflows (
    id uuid primary key,
    owner varchar(64) not null references users,
    name varchar(120) not null,
    policy varchar(16) not null check (policy in ('REQUIRE_SUCCESS','ALL_TERMINAL')),
    state varchar(16) not null default 'RUNNING' check (state in ('RUNNING','SUCCEEDED','FAILED','CANCELLED')),
    created_at timestamptz not null default now(),
    finished_at timestamptz
);
create index workflow_owner_idx on workflows (owner, created_at desc, id desc);
create index workflow_active_idx on workflows (created_at, id) where state = 'RUNNING';

create table recurring_schedules (
    id uuid primary key,
    owner varchar(64) not null references users,
    name varchar(120) not null,
    cron varchar(120) not null,
    job_spec jsonb not null,
    enabled boolean not null default true,
    next_at timestamptz not null,
    created_at timestamptz not null default now()
);
create index schedule_owner_idx on recurring_schedules (owner, created_at desc, id desc);
create index schedule_due_idx on recurring_schedules (next_at, id) where enabled;

create table jobs (
    id uuid primary key,
    owner varchar(64) not null references users,
    name varchar(120) not null,
    handler varchar(32) not null,
    payload jsonb not null,
    priority integer not null check (priority between 0 and 4),
    state varchar(20) not null check (state in ('SCHEDULED','QUEUED','RUNNING','RETRY_WAIT','SUCCEEDED','FAILED','CANCELLED','DEAD_LETTERED')),
    created_at timestamptz not null default now(),
    available_at timestamptz,
    queued_at timestamptz,
    started_at timestamptz,
    finished_at timestamptz,
    expires_at timestamptz,
    timeout_ms integer not null check (timeout_ms between 100 and 300000),
    max_attempts integer not null check (max_attempts between 1 and 10),
    attempt_count integer not null default 0 check (attempt_count >= 0),
    tries integer not null default 0 check (tries >= 0),
    revision bigint not null default 0 check (revision >= 0),
    fence bigint not null default 0 check (fence >= 0),
    worker_id uuid references workers,
    lease_until timestamptz,
    deadline timestamptz,
    result jsonb,
    failure varchar(160),
    workflow_id uuid references workflows,
    schedule_id uuid references recurring_schedules,
    occurrence_at timestamptz,
    check ((state = 'RUNNING') = (worker_id is not null and lease_until is not null and deadline is not null)),
    check ((schedule_id is null) = (occurrence_at is null)),
    unique (schedule_id, occurrence_at)
);
create index jobs_due_idx on jobs (priority, available_at, id) where state in ('SCHEDULED','RETRY_WAIT');
create index jobs_queued_idx on jobs (queued_at, id) where state = 'QUEUED';
create index jobs_lease_idx on jobs (lease_until, id) where state = 'RUNNING';
create index jobs_deadline_idx on jobs (deadline, id) where state = 'RUNNING';
create index jobs_expiry_idx on jobs (expires_at, id) where state in ('SCHEDULED','QUEUED','RETRY_WAIT');
create index jobs_owner_created_idx on jobs (owner, created_at desc, id desc);
create index jobs_created_idx on jobs (created_at desc, id desc);
create index jobs_owner_state_idx on jobs (owner, state, created_at desc, id desc);
create index jobs_state_idx on jobs (state, created_at desc, id desc);
create index jobs_finished_idx on jobs (finished_at) where finished_at is not null;

create table workflow_nodes (
    workflow_id uuid references workflows on delete cascade,
    node_key varchar(64),
    job_id uuid not null unique references jobs,
    primary key (workflow_id, node_key)
);
create table workflow_dependencies (
    workflow_id uuid,
    node_key varchar(64),
    depends_on varchar(64),
    primary key (workflow_id, node_key, depends_on),
    foreign key (workflow_id, node_key) references workflow_nodes on delete cascade,
    foreign key (workflow_id, depends_on) references workflow_nodes on delete cascade,
    check (node_key <> depends_on)
);
create index workflow_reverse_idx on workflow_dependencies (workflow_id, depends_on);

create table job_attempts (
    job_id uuid references jobs on delete cascade,
    number integer,
    fence bigint not null,
    worker_id uuid not null references workers,
    state varchar(20) not null check (state in ('RUNNING','SUCCEEDED','FAILED','TIMED_OUT','LEASE_LOST','CANCELLED')),
    started_at timestamptz not null,
    finished_at timestamptz,
    failure varchar(160),
    primary key (job_id, number),
    unique (job_id, fence)
);
create index attempts_started_idx on job_attempts (started_at);
create index attempts_finished_idx on job_attempts (finished_at) where finished_at is not null;

create table job_events (
    id bigint generated always as identity primary key,
    job_id uuid not null references jobs on delete cascade,
    previous_state varchar(20),
    state varchar(20) not null,
    happened_at timestamptz not null default now(),
    detail varchar(160)
);
create index events_job_idx on job_events (job_id, id desc);
create index events_time_idx on job_events (happened_at desc, id desc);

create table idempotency_keys (
    owner varchar(64) references users,
    key varchar(128),
    request_hash char(64) not null,
    job_id uuid not null unique references jobs deferrable initially deferred,
    primary key (owner, key)
);

create table outbox (
    id bigint generated always as identity primary key,
    job_id uuid not null references jobs on delete cascade,
    revision bigint not null,
    created_at timestamptz not null default now(),
    published_at timestamptz,
    unique (job_id, revision)
);
create index outbox_pending_idx on outbox (id) where published_at is null;
create index outbox_published_idx on outbox (published_at);

create table audit_events (
    id bigint generated always as identity primary key,
    actor varchar(64),
    action varchar(64) not null,
    resource_id uuid,
    happened_at timestamptz not null default now(),
    correlation_id varchar(64)
);
