# Deploying the Trata server on AWS

## Architecture (MVP)

```
phone app / responder browser ──HTTPS──▶ EC2 (t3.medium, Amazon Linux 2023)
                                          ├─ Caddy (TLS, optional profile "https")
                                          └─ trata-server container (FastAPI + Whisper, 1 worker)
                                               ├─ SQLite (WAL) on EBS gp3 volume  /srv/trata/data
                                               ├─ Whisper model cache on EBS      /srv/trata/hf-cache
                                               └─ audio ──▶ S3 (private, SSE, instance role)
logs ──▶ CloudWatch Logs /trata/server        image ◀── ECR trata-server
```

**Why EC2 + EBS rather than ECS Fargate + RDS:** the server uses SQLite (WAL) directly with hand-written SQL,
in-memory responder sessions, and WebSockets in one process. Moving to PostgreSQL today would mean rewriting every
query on the deadline, and Fargate's disk is ephemeral (SQLite WAL over EFS is unreliable). One instance with a
dedicated EBS volume keeps the database on a local block device, survives restarts and redeploys, and can be
snapshotted. Audio, the bulk of the data, goes to S3. Limits: one instance only (no horizontal scaling), and
responders sign in again after a container restart. Moving to RDS later only touches the `q()` storage layer.

## Prerequisites

- AWS CLI v2 configured as an admin for the account, plus Docker with buildx on the machine that builds.
- Region in all commands below: `ap-south-1` (Mumbai). Change `R` if needed.

> **Cost:** everything below creates billable resources (EC2 t3.medium ≈ $0.045/h, 20 GB gp3, S3, CloudWatch).
> Nothing has been created yet. Run these commands yourself.

## 1. One-time setup (copy-paste)

```bash
R=ap-south-1
ACCOUNT=$(aws sts get-caller-identity --query Account --output text)
BUCKET=trata-audio-$ACCOUNT
cd deploy/aws

# S3 bucket: private, encrypted, no public access
aws s3api create-bucket --bucket $BUCKET --region $R --create-bucket-configuration LocationConstraint=$R
aws s3api put-public-access-block --bucket $BUCKET --public-access-block-configuration \
  BlockPublicAcls=true,IgnorePublicAcls=true,BlockPublicPolicy=true,RestrictPublicBuckets=true
aws s3api put-bucket-encryption --bucket $BUCKET --server-side-encryption-configuration \
  '{"Rules":[{"ApplyServerSideEncryptionByDefault":{"SSEAlgorithm":"AES256"}}]}'

# IAM role for the instance (S3 audio prefix, ECR pull, CloudWatch logs, SSM for deploys)
aws iam create-role --role-name trata-ec2 --assume-role-policy-document file://iam-trust-ec2.json
sed "s/__BUCKET__/$BUCKET/g" iam-policy.json > /tmp/trata-policy.json
aws iam put-role-policy --role-name trata-ec2 --policy-name trata-app --policy-document file:///tmp/trata-policy.json
aws iam attach-role-policy --role-name trata-ec2 --policy-arn arn:aws:iam::aws:policy/AmazonSSMManagedInstanceCore
aws iam create-instance-profile --instance-profile-name trata-ec2
aws iam add-role-to-instance-profile --instance-profile-name trata-ec2 --role-name trata-ec2

# Security group: 80/443 for HTTPS (Caddy), 8000 only if you run HTTP-only. No SSH needed (use SSM).
VPC=$(aws ec2 describe-vpcs --region $R --filters Name=is-default,Values=true --query 'Vpcs[0].VpcId' --output text)
SG=$(aws ec2 create-security-group --region $R --group-name trata-sg --description "Trata server" --vpc-id $VPC --query GroupId --output text)
for p in 80 443 8000; do aws ec2 authorize-security-group-ingress --region $R --group-id $SG --protocol tcp --port $p --cidr 0.0.0.0/0; done

# Instance: 30 GB root + 20 GB data volume (kept on termination), Docker installed by user-data
AMI=$(aws ssm get-parameter --region $R --name /aws/service/ami-amazon-linux-latest/al2023-ami-kernel-default-x86_64 --query Parameter.Value --output text)
sleep 10  # instance profile propagation
IID=$(aws ec2 run-instances --region $R --image-id $AMI --instance-type t3.medium \
  --iam-instance-profile Name=trata-ec2 --security-group-ids $SG --user-data file://user-data.sh \
  --metadata-options HttpTokens=required,HttpPutResponseHopLimit=2 \
  --block-device-mappings '[{"DeviceName":"/dev/xvda","Ebs":{"VolumeSize":30,"VolumeType":"gp3"}},
                            {"DeviceName":"/dev/sdf","Ebs":{"VolumeSize":20,"VolumeType":"gp3","DeleteOnTermination":false,"Encrypted":true}}]' \
  --tag-specifications 'ResourceType=instance,Tags=[{Key=Name,Value=trata-server}]' \
  --query 'Instances[0].InstanceId' --output text)
aws ec2 wait instance-status-ok --region $R --instance-ids $IID
EIP=$(aws ec2 allocate-address --region $R --query AllocationId --output text)
aws ec2 associate-address --region $R --instance-id $IID --allocation-id $EIP
IP=$(aws ec2 describe-addresses --region $R --allocation-ids $EIP --query 'Addresses[0].PublicIp' --output text)
echo "INSTANCE_ID=$IID  IP=$IP  DOMAIN=${IP//./-}.sslip.io  BUCKET=$BUCKET"
```

`HttpPutResponseHopLimit=2` lets the container read the instance-role credentials. `sslip.io` gives a free
hostname for the IP so Caddy can get a Let's Encrypt certificate. Use your own domain if you have one.

## 2. Build and push the image (from the repo root)

```bash
AWS_REGION=ap-south-1 ./deploy/aws/deploy.sh
# Optional: bake Whisper into the image (no model download at start):
# PRELOAD_WHISPER=small AWS_REGION=ap-south-1 ./deploy/aws/deploy.sh
```

## 3. First start on the instance

Open a shell with `aws ssm start-session --region $R --target $IID`, then:

```bash
sudo -i
cd /srv/trata/app
curl -fsSLO https://raw.githubusercontent.com/<owner>/<repo>/<branch>/deploy/aws/docker-compose.aws.yml
cat > .env <<'ENV'
RESPONDER_USERNAME=responder
RESPONDER_PASSWORD=<strong password>
RESPONDER_PHONE=+91XXXXXXXXXX
S3_BUCKET=trata-audio-<account-id>
S3_PREFIX=audio/
AWS_REGION=ap-south-1
WHISPER_MODEL=small
TRATA_IMAGE=<account>.dkr.ecr.ap-south-1.amazonaws.com/trata-server:<tag printed by deploy.sh>
DOMAIN=<a-b-c-d>.sslip.io
ENV
chmod 600 .env
aws ecr get-login-password --region ap-south-1 | docker login --username AWS --password-stdin <account>.dkr.ecr.ap-south-1.amazonaws.com
docker compose -f docker-compose.aws.yml --profile https up -d   # drop "--profile https" for HTTP-only on :8000
```

(If the repo is private, copy `docker-compose.aws.yml` across in the SSM session, for example with a heredoc.)

The first start downloads the Whisper `small` model (~480 MB) into `/srv/trata/hf-cache`. Later starts reuse it.

## 4. Health checks

```bash
curl -fsS https://$DOMAIN/healthz                 # liveness: {"ok":true,...}
curl -fsS "https://$DOMAIN/healthz?deep=1"        # + db_ok, s3_ok, whisper_loaded
RESPONDER_PASSWORD=... server/.venv/bin/python server/smoke_test.py https://$DOMAIN --whisper   # full API check (synthetic SOS)
```

Then open `https://$DOMAIN/` and sign in to the dashboard. In the phone app, set the server URL to `https://$DOMAIN`.
Logs: `aws logs tail /trata/server --follow --region ap-south-1`.

## 5. Updates and rollback

```bash
# Deploy a new commit (build, push, pull and restart on the instance via SSM)
AWS_REGION=ap-south-1 INSTANCE_ID=$IID DOMAIN=$DOMAIN ./deploy/aws/deploy.sh --remote

# Roll back: point at the previous tag (list: aws ecr list-images --repository-name trata-server)
SKIP_BUILD=1 TAG=<old-sha> AWS_REGION=ap-south-1 INSTANCE_ID=$IID DOMAIN=$DOMAIN ./deploy/aws/deploy.sh --remote
# or on the instance: sed -i 's|^TRATA_IMAGE=.*|TRATA_IMAGE=<old image uri>|' .env && docker compose -f docker-compose.aws.yml --profile https up -d
```

The database schema only uses `CREATE TABLE IF NOT EXISTS`, so rolling back the image never touches data.

## 6. Backups

```bash
# Nightly EBS snapshots of the data volume (Data Lifecycle Manager), or ad hoc:
VOL=$(aws ec2 describe-instances --region $R --instance-ids $IID --query "Reservations[0].Instances[0].BlockDeviceMappings[?DeviceName=='/dev/sdf'].Ebs.VolumeId" --output text)
aws ec2 create-snapshot --region $R --volume-id $VOL --description "trata data $(date +%F)"
# Consistent SQLite copy on the instance (safe while running):
docker exec trata-server python -c "import sqlite3; s=sqlite3.connect('/data/trata.db'); s.backup(sqlite3.connect('/data/backup.db'))"
```

## Environment variables

| Variable | Required | Meaning |
|---|---|---|
| `RESPONDER_PASSWORD` | yes | Dashboard password, 8+ characters |
| `RESPONDER_PHONE` | yes | E.164 number the phone app calls and texts (never 112/100/101/102/108) |
| `RESPONDER_USERNAME` | no | Default `responder` |
| `S3_BUCKET` | no | Store audio in this private bucket. Empty means local disk under `AUDIO_DIR` |
| `S3_PREFIX` | no | Key prefix, default `audio/` (the IAM policy is scoped to it) |
| `AWS_REGION` | with S3 | Bucket region |
| `WHISPER_MODEL` | no | `small` (default in Docker) or `large-v3-turbo` (needs ~6 GB RAM) |
| `DATABASE_PATH`, `AUDIO_DIR`, `HF_HOME` | no | Set by the image and compose file to paths under `/data` |

No AWS keys anywhere: boto3 uses the instance role.
