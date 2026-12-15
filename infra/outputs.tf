output "events_endpoint_url" {
  value = "${aws_api_gateway_stage.dev.invoke_url}/events"
}

output "sqs_main_queue_url" {
  value = aws_sqs_queue.events_main.url
}

output "sqs_dlq_url" {
  value = aws_sqs_queue.events_dlq.url
}

output "dynamodb_idempotency_table" {
  value = aws_dynamodb_table.idempotency.name
}

output "s3_raw_bucket" {
  value = aws_s3_bucket.raw_events.bucket
}