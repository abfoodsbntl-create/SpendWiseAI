-- Apply this migration in the Supabase SQL Editor for your project.
-- Client apps must use only a publishable/anon key; never put service_role in an Android build.
create table if not exists public.finance_entries (
    id uuid primary key,
    user_id uuid not null default auth.uid() references auth.users (id) on delete cascade,
    title text not null check (char_length(title) between 1 and 160),
    amount numeric(14, 2) not null check (amount > 0),
    category text not null default 'Other' check (char_length(category) between 1 and 40),
    kind text not null check (kind in ('EXPENSE', 'INCOME')),
    created_at timestamptz not null default now(),
    constraint finance_entries_owner_id_unique unique (user_id, id)
);

create index if not exists finance_entries_owner_created_idx
    on public.finance_entries (user_id, created_at desc);

alter table public.finance_entries enable row level security;
alter table public.finance_entries force row level security;

create policy "Users can read their own finance entries"
    on public.finance_entries for select to authenticated
    using ((select auth.uid()) = user_id);

create policy "Users can add their own finance entries"
    on public.finance_entries for insert to authenticated
    with check ((select auth.uid()) = user_id);

create policy "Users can update their own finance entries"
    on public.finance_entries for update to authenticated
    using ((select auth.uid()) = user_id)
    with check ((select auth.uid()) = user_id);

create policy "Users can delete their own finance entries"
    on public.finance_entries for delete to authenticated
    using ((select auth.uid()) = user_id);

grant select, insert, update, delete on public.finance_entries to authenticated;
revoke all on public.finance_entries from anon;
