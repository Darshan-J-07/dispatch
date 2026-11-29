create index jobs_name_idx on jobs (lower(name) text_pattern_ops);
create index jobs_owner_name_idx on jobs (owner, lower(name) text_pattern_ops);
create index jobs_schedule_active_idx on jobs (schedule_id) where state in ('SCHEDULED','QUEUED','RUNNING','RETRY_WAIT');
create index jobs_started_idx on jobs (started_at) where started_at is not null;
