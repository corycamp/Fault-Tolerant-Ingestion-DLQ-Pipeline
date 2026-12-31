package com.example.ingest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import com.example.ingest.MessageBodyValidator.EventData;
import com.example.ingest.MessageBodyValidator.ValidationResult;

import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.DynamoDbException;
import software.amazon.awssdk.services.dynamodb.model.PutItemRequest;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.DeleteMessageRequest;
import software.amazon.awssdk.services.sqs.model.GetQueueUrlRequest;
import software.amazon.awssdk.services.sqs.model.GetQueueUrlResponse;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageRequest;


public class App {
    private static final AtomicBoolean RUNNING = new AtomicBoolean(true);
    public static void main(String[] args)
    {
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            System.out.println("Shutdown signal received; draining current batch...");
            RUNNING.set(false);
        }));
        System.out.println("Ingesting Message Queue from AWS SQS");

        //Check system enironment variables before opening clients
        String queueName = System.getenv("SQS_QUEUE_NAME");
        String bucketName = System.getenv("S3_BUCKET_NAME");
        String dynamoDBTableName = System.getenv("DYNAMODB_TABLE_NAME");

        if(queueName == null || queueName.isBlank() || bucketName == null || bucketName.isBlank() || dynamoDBTableName == null || dynamoDBTableName.isBlank())
        {
            System.err.println("Set SQS_QUEUE_NAME, S3_BUCKET_NAME, and DYNAMODB_TABLE_NAME environment variables.");
            return;
        }
        else
        {
            retrieveMessage(queueName, bucketName, dynamoDBTableName);
        }
    }

    public static void retrieveMessage(String queueName, String bucketName, String dynamoDBTableName)
    {
        try
        (
            SqsClient sqsClient = SqsClient.builder().build();
            S3Client s3Client = S3Client.builder().build();
            DynamoDbClient dynamoDbClient = DynamoDbClient.builder().build();
        )
        {
            //Set SQS client URL so we can view messages
            GetQueueUrlRequest getQueueUrlRequest = GetQueueUrlRequest.builder().queueName(queueName).build();
            GetQueueUrlResponse getQueueUrlResponse = sqsClient.getQueueUrl(getQueueUrlRequest);
            String queueUrl = getQueueUrlResponse.queueUrl();

            System.out.println("Queue URL: " + queueUrl);

            //Receive Messages
            ReceiveMessageRequest receiveMessageRequest = ReceiveMessageRequest.builder().queueUrl(queueUrl).waitTimeSeconds(20).maxNumberOfMessages(10).build();

            while (RUNNING.get()) {
                List<Message> messages = sqsClient.receiveMessage(receiveMessageRequest).messages();
                
                System.out.println("size of messages = " + messages.size());
                for(Message message:messages)
                {
                    LocalDate date = LocalDate.now(ZoneOffset.UTC);
                
                    //Create delete message request
                    DeleteMessageRequest deleteMessageRequest = DeleteMessageRequest.builder().queueUrl(queueUrl).receiptHandle(message.receiptHandle()).build();
                
                    //Create s3 key
                    String messageBody = message.body();
                
                    System.out.println("RAW BODY: " + messageBody);
                    //validate message body for malformed or missing json
                    ValidationResult validator = MessageBodyValidator.validate(messageBody);
                
                    if(validator instanceof MessageBodyValidator.ValidationResult.Invalid invalid)
                    {
                        System.err.println("Invalid message: " + invalid.errors());
                        continue;
                    }
                    else if(validator instanceof MessageBodyValidator.ValidationResult.Valid valid)
                    {
                        EventData event = valid.event();
                    
                        //Create s3 key
                        String s3key = "raw/year=" + date.getYear()
                            + "/month=" + String.format("%02d", date.getMonthValue())
                            + "/day=" + String.format("%02d", date.getDayOfMonth())
                            + "/event_type=" + event.event_type()
                            + "/" + event.event_id() + ".json";
                    
                        //Checks if event_id exists in dynamoDB and skips if it does
                        try
                        {
                            long ttlSeconds = Instant.now().plus(Duration.ofDays(7)).getEpochSecond();
                            Map<String, AttributeValue> item = Map.of(
                                "event_id", AttributeValue.fromS(event.event_id()),
                                "ttl", AttributeValue.fromN(Long.toString(ttlSeconds))
                            );
                        
                            PutItemRequest dynamoDbRequest = PutItemRequest.builder().tableName(dynamoDBTableName)
                            .item(item)
                            .conditionExpression("attribute_not_exists(event_id)")
                            .build();
                        
                            dynamoDbClient.putItem(dynamoDbRequest);
                        }
                        catch(ConditionalCheckFailedException exception)
                        {
                            System.out.println("Event already exists");
                            sqsClient.deleteMessage(deleteMessageRequest);
                            System.out.println("Message with Id - " + message.messageId() + "  has been deleted from queue");
                            continue;
                        }
                        catch(DynamoDbException exception)
                        {
                            System.err.println("Issue writing to DynamoDB");
                            exception.printStackTrace();
                            continue;
                        }
                    
                        try
                        {
                            PutObjectRequest request = PutObjectRequest.builder().bucket(bucketName).key(s3key).contentType("application/json").build();
                            PutObjectResponse response = s3Client.putObject(request, RequestBody.fromString(messageBody, StandardCharsets.UTF_8));
                        
                            if(response.sdkHttpResponse().isSuccessful())
                            {
                                //Delete message from queue if successfully added to s3
                                sqsClient.deleteMessage(deleteMessageRequest);
                                System.out.println("Message with Id - " + message.messageId() + "  has been deleted from queue");
                            }
                        }
                        catch(Exception exception)
                        {
                            System.out.println("Issue putting object in S3");
                            exception.printStackTrace();
                        }
                    }
                }
            }
        }
        catch(Exception exception)
        {
            exception.printStackTrace();
        }
    }
}