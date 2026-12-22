# Learn and publish Tomato Live in Java

The Java baseline has its own Git history. Do not combine the two database files or force-push over an existing project. If you already published the Python version and need a single competition repository, keep its history and migrate on a branch there. Confirm the submission window before publishing.

## Day 1 • Restore the Java repository and run the app

Install Git, GitHub CLI, JDK 21 and Maven. Extract the ZIP. In PowerShell, from the directory containing the bundle, run these commands.

```powershell
git clone tomato-live-java.bundle tomato-live-java
cd tomato-live-java
git remote remove origin
git log -1 --oneline
mvn test
.\run.ps1
```

Removing origin here removes the local bundle path from this fresh clone. The source directory in the ZIP is a reading copy. Work in the clone. Open http://localhost:8080/docs. In another PowerShell window in the clone, check git config user.name and git config user.email. Set your identity for future commits. After the brief unlocks run the following.

```powershell
.\publish.ps1
```

The script checks the authenticated GitHub username and asks before creating a public tomato-live-java repository. If scripts are disabled you can use the manual run steps in README and these GitHub CLI commands after reviewing git log --stat.

```powershell
gh auth login
gh auth setup-git
gh repo create tomato-live-java --public --source=. --remote=origin --push
git push -u origin main
```

Trace Orders.create from @PostMapping to JdbcTemplate. A Java record represents the validated input. @Transactional makes the writes succeed or fail together. Explain why a customer's retry has the same order ID.

## Day 2 • Payments and order transitions

Read Auth.verify, Orders.webhook and BackendTest.paymentAndIdempotency. The provider signs bytes. A space changes the signed message even if the parsed JSON is identical. Add a test that signs a valid body, appends a space and expects 401. Assert the order remains unpaid. Commit as "Test raw webhook integrity".

## Day 3 • Dispatch concurrency

Read Dispatch.tick and Riders.accept. Hand-trace two orders and a capacity-one rider. Add a test with two separate orders ready at the same time and one rider outside the radius. Verify only one live offer exists. Move the second rider inside, then verify a second offer. Commit as "Test radius and capacity together".

## Day 4 • Tracking and support

Read Tracking.changed and Support.ask. One kilometre at 20 km/h takes 180 seconds. Add a test that backdates the assigned rider by 61 seconds, asks why the delivery is late and checks STALE_LOCATION and a null ETA. Send another ping and check the ETA returns. Commit as "Verify stale tracking recovery".

## Day 5 • Deployment and evidence

Run mvn test -Dorders=200 and mvn test -Dorders=300. Deploy the container with the settings in README. Check the repository, /health and /docs in an incognito window. Write RELEASE.md with actual host, commit, measured load results and remaining limitations. Update the AI usage log. Commit as "Record verified release results".

## Daily Git routine

Review and stage only the changes you actually made. Replace the commit message each day.

```powershell
mvn test
git status --short
git add src/test/java/live/tomato/BackendTest.java README.md
git diff --cached
git commit -m "Test raw webhook integrity"
git push
```

Day 5 also requires staging RELEASE.md. Never backdate commits. If the port started after the first day, preserve the real history and check the organizer's five-day rule.
