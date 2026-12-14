
-- SpendWiseAI
-- Migration preflight only.
-- Does not modify the database.

do $$
begin
    raise notice 'SpendWiseAI migration preflight started';

    if to_regclass('public.finance_entries') is null then
        raise notice 'finance_entries does not exist. Fresh installation path required.';
    else
        raise notice 'finance_entries already exists. Existing schema inspection required.';
    end if;
end $$;
