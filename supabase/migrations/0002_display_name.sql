-- Phase 6c: what Myla calls you.
-- Run once in the Supabase SQL Editor. Safe to run twice.
alter table public.settings
  add column if not exists display_name text
  check (display_name is null or length(display_name) <= 60);
