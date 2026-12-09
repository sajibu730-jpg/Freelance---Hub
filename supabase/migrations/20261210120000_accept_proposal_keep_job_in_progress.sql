-- Keep the job in progress after a proposal is accepted.
-- The active contract and rejected competing proposals are created atomically.

create or replace function freelance_hub_private.accept_job_proposal(p_proposal_id uuid)
returns public.contracts
language plpgsql
security definer
set search_path to ''
as $function$
declare
  v_proposal public.proposals%rowtype;
  v_job public.jobs%rowtype;
  v_contract public.contracts%rowtype;
begin
  if auth.uid() is null then
    raise exception 'Authentication required' using errcode = '28000';
  end if;

  -- Lock the parent job first. All accept operations for one job serialize
  -- on this row before locking proposal rows, avoiding cross-proposal deadlocks.
  select j.* into v_job
  from public.jobs j
  where j.id = (
      select p.job_id from public.proposals p where p.id = p_proposal_id
    )
    and j.owner_id = auth.uid()
    and j.status = 'open'
  for update;

  if not found then
    raise exception 'Proposal not found or job is no longer open' using errcode = 'P0002';
  end if;

  select p.* into v_proposal
  from public.proposals p
  where p.id = p_proposal_id
    and p.job_id = v_job.id
    and p.status in ('pending', 'submitted', 'shortlisted')
  for update;

  if not found then
    raise exception 'Proposal not found or no longer actionable' using errcode = 'P0002';
  end if;

  insert into public.contracts (
    job_id, proposal_id, client_id, freelancer_id,
    agreed_budget_minor, currency, status
  ) values (
    v_job.id, v_proposal.id, v_job.owner_id, v_proposal.freelancer_id,
    v_proposal.proposed_budget_minor, v_proposal.currency, 'active'
  )
  returning * into v_contract;

  update public.proposals
  set status = case when id = v_proposal.id then 'accepted' else 'rejected' end,
      updated_at = now()
  where job_id = v_job.id
    and status in ('pending', 'submitted', 'shortlisted');

  -- An accepted job remains active/in progress, not closed. The existing
  -- contract prevents the client from accepting another proposal.
  update public.jobs
  set status = 'in_progress', updated_at = now()
  where id = v_job.id;

  return v_contract;
end;
$function$;
