# Project memory — repository continuation

5 November2026: all three original dev folders pulled; all work now confined to them under Huy’s updated instruction. Original unrelated scripts and mobile lockfile preserved; temporary worktrees removed.

368 implemented/verified/pushed before369: backendf1872654737c407d91f95058f59294cbaaa123f1/mobile18470344529593d9a0ebc0dc0698a6447e46dc79, feature/dfoi-368-my-reviews. 40backend/20mobile tests pass. Manual092/device checks and one cached-rating discrepancy investigation pending.

369 independent feature/dfoi-369-pharmacist-ranking from fresh origin/dev347d89a. Dedicated ranked cursor/RPC path, current fee hydration and compatible legacy UUID paging. 37backend tests pass (Controller13,Repository6,Decision8,Checkout10). Mobile72tests/scoped analysis and43 isolated PostgreSQL assertions pass. Handoff: DFOI-369-handoff.md; full setup/SRS supplement in mobile docs. No shared writes/startup, merge,deploy,Jira transitions or lifecycle restoration. Manual093,hosted concurrent-instance/database and phone readiness remain pending. External Downloads documentation unchanged under latest folder restriction.
