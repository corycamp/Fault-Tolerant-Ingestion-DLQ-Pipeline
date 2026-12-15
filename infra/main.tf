terraform {
    required_version = ">=1.6.0"
    required_providers {
        aws = {
            source = "hashicorp/aws"
            version = "~> 5.0"
        }
    }
}

provider "aws" {
    region = var.aws_region
}

data "aws_caller_identity" "current" {}

resource "random_id" "suffix" {
    byte_length = 3
}

# Raw S3 bucket (block public access)
resource "aws_s3_bucket" "raw_events" {
    bucket = "${var.project_name}-raw-${random_id.suffix.hex}"
    force_destroy = true
}

resource "aws_s3_bucket_public_access_block" "raw_events" {
    bucket = aws_s3_bucket.raw_events.id

    block_public_acls = true
    block_public_policy = true
    ignore_public_acls = true
    restrict_public_buckets = true
}

# SQS Dead-Letter Queue + Main Queue with redrive policy
resource "aws_sqs_queue" "events_dlq" {
    name = "${var.project_name}-events-dlq"
    message_retention_seconds = 1209600 # 14 days
}

resource "aws_sqs_queue" "events_main" {
    name = "${var.project_name}-events-main"
    visibility_timeout_seconds = 30
    message_retention_seconds = 345600 # 4 days

    redrive_policy = jsonencode({
        deadLetterTargetArn = aws_sqs_queue.events_dlq.arn
        maxReceiveCount = 2
    })
}

# DynamoDB idempotency table
resource "aws_dynamodb_table" "idempotency" {
    name = "${var.project_name}-idempotency"
    billing_mode = "PAY_PER_REQUEST"
    hash_key = "event_id"

    attribute {
        name = "event_id"
        type = "S"
    }

    ttl {
        attribute_name = "expires_at"
        enabled = true
    }
}

# IAM role allowing API Gateway to send messages to SQS
data "aws_iam_policy_document" "apigw_assume" {
    statement{
        actions = ["sts:AssumeRole"]
        principals {
            type = "Service"
            identifiers = ["apigateway.amazonaws.com"]
        }
    }
}

resource "aws_iam_role" "apigw_sqs" {
    name = "${var.project_name}-apigw-sqs-role"
    assume_role_policy = data.aws_iam_policy_document.apigw_assume.json
}

data "aws_iam_policy_document" "apigw_sqs_send" {
    statement {
        actions = ["sqs:SendMessage"]
        resources = [aws_sqs_queue.events_main.arn]
    }
}

resource "aws_iam_role_policy" "apigw_sqs_send" {
    name = "${var.project_name}-apigw-sqs-send"
    role = aws_iam_role.apigw_sqs.id
    policy = data.aws_iam_policy_document.apigw_sqs_send.json
}

# REST API Gateway with POST /events -> SQS SendMessage
resource "aws_api_gateway_rest_api" "ingest" {
    name = "${var.project_name}-api"
}

resource "aws_api_gateway_resource" "events" {
    rest_api_id = aws_api_gateway_rest_api.ingest.id
    parent_id = aws_api_gateway_rest_api.ingest.root_resource_id
    path_part = "events"
}

resource "aws_api_gateway_method" "post_events" {
  rest_api_id   = aws_api_gateway_rest_api.ingest.id
  resource_id   = aws_api_gateway_resource.events.id
  http_method   = "POST"
  authorization = "NONE"
}

resource "aws_api_gateway_method_response" "accepted_202" {
  rest_api_id = aws_api_gateway_rest_api.ingest.id
  resource_id = aws_api_gateway_resource.events.id
  http_method = aws_api_gateway_method.post_events.http_method
  status_code = "202"
}

resource "aws_api_gateway_integration" "sqs_send" {
  rest_api_id             = aws_api_gateway_rest_api.ingest.id
  resource_id             = aws_api_gateway_resource.events.id
  http_method             = aws_api_gateway_method.post_events.http_method
  integration_http_method = "POST"
  type                    = "AWS"
  credentials             = aws_iam_role.apigw_sqs.arn
  passthrough_behavior    = "WHEN_NO_TEMPLATES"
  uri                     = "arn:aws:apigateway:${var.aws_region}:sqs:path/${data.aws_caller_identity.current.account_id}/${aws_sqs_queue.events_main.name}"

  request_parameters = {
    "integration.request.header.Content-Type" = "'application/x-www-form-urlencoded'"
  }

  request_templates = {
    "application/json" = "Action=SendMessage&MessageBody=$util.urlEncode($input.body)"
  }

  depends_on = [aws_iam_role_policy.apigw_sqs_send]
}

resource "aws_api_gateway_integration_response" "accepted_202" {
  rest_api_id = aws_api_gateway_rest_api.ingest.id
  resource_id = aws_api_gateway_resource.events.id
  http_method = aws_api_gateway_method.post_events.http_method
  status_code = aws_api_gateway_method_response.accepted_202.status_code

  depends_on = [aws_api_gateway_integration.sqs_send]
}

resource "aws_api_gateway_deployment" "ingest" {
  rest_api_id = aws_api_gateway_rest_api.ingest.id

  triggers = {
    redeploy = sha1(jsonencode([
      aws_api_gateway_resource.events.id,
      aws_api_gateway_method.post_events.id,
      aws_api_gateway_integration.sqs_send.id,
    ]))
  }

  lifecycle {
    create_before_destroy = true
  }
}

resource "aws_api_gateway_stage" "dev" {
  deployment_id = aws_api_gateway_deployment.ingest.id
  rest_api_id   = aws_api_gateway_rest_api.ingest.id
  stage_name    = "dev"
}