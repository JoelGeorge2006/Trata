#!/bin/bash
# Build the server image, push it to ECR, and (with --remote) roll it out on the instance over SSM.
#   AWS_REGION=ap-south-1 ./deploy/aws/deploy.sh                      # build + push, prints the image URI
#   AWS_REGION=ap-south-1 INSTANCE_ID=i-... ./deploy/aws/deploy.sh --remote
#   Rollback: SKIP_BUILD=1 TAG=<old-sha> INSTANCE_ID=i-... ./deploy/aws/deploy.sh --remote
set -euo pipefail
cd "$(dirname "$0")/../.."
REGION=${AWS_REGION:-ap-south-1}
ACCOUNT=$(aws sts get-caller-identity --query Account --output text)
REPO=${ECR_REPO:-trata-server}
TAG=${TAG:-$(git rev-parse --short HEAD)}
REG="$ACCOUNT.dkr.ecr.$REGION.amazonaws.com"
IMAGE="$REG/$REPO:$TAG"

aws ecr describe-repositories --repository-names "$REPO" --region "$REGION" >/dev/null 2>&1 \
  || aws ecr create-repository --repository-name "$REPO" --region "$REGION" --image-scanning-configuration scanOnPush=true >/dev/null
aws ecr get-login-password --region "$REGION" | docker login --username AWS --password-stdin "$REG"
if [ "${SKIP_BUILD:-}" = "1" ]; then
  echo "SKIP_BUILD=1: deploying the existing image $IMAGE"
else
  docker buildx build --platform linux/amd64 --target server ${PRELOAD_WHISPER:+--build-arg PRELOAD_WHISPER=$PRELOAD_WHISPER} \
    -t "$IMAGE" -t "$REG/$REPO:latest" --push .
  echo "pushed $IMAGE"
fi

if [ "${1:-}" = "--remote" ]; then
  : "${INSTANCE_ID:?set INSTANCE_ID}"
  PROFILE_ARGS=""; [ -n "${DOMAIN:-}" ] && PROFILE_ARGS="--profile https"
  CMD="cd /srv/trata/app && aws ecr get-login-password --region $REGION | docker login --username AWS --password-stdin $REG \
&& sed -i 's|^TRATA_IMAGE=.*|TRATA_IMAGE=$IMAGE|' .env && docker compose -f docker-compose.aws.yml $PROFILE_ARGS pull \
&& docker compose -f docker-compose.aws.yml $PROFILE_ARGS up -d && sleep 15 && curl -fsS 'http://127.0.0.1:8000/healthz?deep=1'"
  aws ssm send-command --region "$REGION" --instance-ids "$INSTANCE_ID" --document-name AWS-RunShellScript \
    --parameters "commands=[\"$CMD\"]" --query Command.CommandId --output text
  echo "rollout sent; check: aws ssm list-command-invocations --region $REGION --details --command-id <id>"
fi
