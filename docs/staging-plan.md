# Disposable AWS staging plan

The repository defines the AWS environment; no AWS environment has been created or verified. This plan describes the first staging run. The [operations guide](operations.md) remains the source for the exact bootstrap, migration, deployment, rollback, and teardown commands.

## Scope and estimated spend

Use the existing single-task, single-zone `infra/aws` configuration with a `db.t4g.micro`, 20 GiB of RDS storage, a public Application Load Balancer, one 0.25-vCPU/1-GiB Fargate task, one task public IPv4 address, CloudWatch logs, one runtime secret, ECR, and S3 state. Leave `desired_count = 0` until the migration task succeeds. Do not enable Multi-AZ or a second task for this first run.

For a 730-hour month in `us-east-1`, budget **about $55–$80 before data transfer, taxes, and unexpected usage**. The large recurring items are the load balancer and LCUs (roughly $20–$30), the Fargate task (roughly $11), RDS compute and 20 GiB storage (roughly $15–$25), and public IPv4 (roughly $4). Logs, Secrets Manager, ECR, and S3 add smaller usage-dependent charges. These are planning estimates, not a provider quote; confirm current prices and the Terraform plan for the chosen region and set an AWS Budget alert before applying. A 48-hour disposable run can still incur monthly minimums and usage charges, so record actual costs afterward.

## Inputs and release order

1. Select the AWS account and region, domain, HTTPS identity provider, monthly spending ceiling, and alert destination in [cloud launch inputs](cloud-launch-inputs.md). Use an existing authorized AWS CLI/SSO session. Keep credentials and Terraform state outside Git.
2. Run the offline preflight, then the read-only AWS preflight against those inputs. Check certificate coverage and expiry, RDS class availability, service quotas, ECR repository, state bucket, and runtime secret metadata. The existing `reports/cloud-readiness.json` records missing inputs and does not prove readiness.
3. Run `terraform fmt -check` and `terraform validate` for both `infra/bootstrap` and `infra/aws` after provider initialization. Review and save each plan. Bootstrap encrypted state storage and immutable ECR first, then publish a tested Linux AMD64 image and record its ECR digest. Provision the application stack with zero web tasks.
4. Point the selected hostname at the ALB. Run the one-shot migration task and confirm exit code zero and the restricted runtime grants. Deploy the recorded image digest. Verify TLS, `/actuator/health/readiness`, and the intended ECS task revision.
5. With authenticated staging identities and disposable product data, run `./scripts/smoke.sh https://HOST`, then the campus-store demo. Run the last-item race with two distinct customers and inspect both the HTTP results and database records: one reservation, zero available units. Record the digest, commands, request IDs, result counts, and whether resources remain running. Do not report latency without request count, concurrency, environment, and measurement method.

## Recovery and teardown

If migration fails, leave the service at zero tasks and inspect the migration log; do not deploy the web task. If deployment or readiness fails, use the existing release script's previous-task rollback, then confirm the restored revision and an authenticated reservation flow. Image rollback does not undo an applied Flyway migration; migrations must remain compatible with the previous image. Use disposable data for this run.

After collecting evidence, scale the service to zero, retain the final database snapshot according to the chosen retention policy, and remove the staging stack and bootstrap resources only through reviewed Terraform plans. RDS deletion protection, `prevent_destroy`, and protected ECR/state resources require deliberate teardown decisions; do not bypass them to clear an error. Verify the ECS service, ALB, RDS instance, public IPv4, and billable logs or storage are absent or explicitly retained, then record the final resource status and cost.

**Authorization boundary:** Review the account, region, current price estimate, saved Terraform plans, and teardown/retention choices before any billable apply, image publication, or public DNS change.
