package com.example.ingest;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.DeleteMessageRequest;
import software.amazon.awssdk.services.sqs.model.GetQueueUrlRequest;
import software.amazon.awssdk.services.sqs.model.GetQueueUrlResponse;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageRequest;


/*
    TODO: Read SQS
    Read the SQS json data sent from test curl, process that json data into a file and store into S3.
    If S3 successful, delete message from queue.
*/

public class App {
    public static void main(String[] args)
    {
        System.out.println("Ingesting Message Queue from AWS SQS");

        String queueName = System.getenv("SQS_QUEUE_NAME");
        String bucketName = System.getenv("S3_BUCKET_NAME");

        if(queueName == null || queueName.isBlank() || bucketName == null || bucketName.isBlank())
        {
            System.err.println("Set both SQS_QUEUE_NAME and S3_BUCKET_NAME environment variables.");
            return;
        }
        else
        {
            retrieveMessage(queueName, bucketName);
        }
    }

    public static void retrieveMessage(String queueName, String bucketName)
    {
        try
        (
            SqsClient sqsClient = SqsClient.builder().build();
            S3Client s3Client = S3Client.builder().build();
        )
        {
            GetQueueUrlRequest getQueueUrlRequest = GetQueueUrlRequest.builder().queueName(queueName).build();
            GetQueueUrlResponse getQueueUrlResponse = sqsClient.getQueueUrl(getQueueUrlRequest);
            String queueUrl = getQueueUrlResponse.queueUrl();

            System.out.println("Queue URL: " + queueUrl);

            //Receive Messages
            ReceiveMessageRequest receiveMessageRequest = ReceiveMessageRequest.builder().queueUrl(queueUrl).waitTimeSeconds(10).maxNumberOfMessages(5).build();
            List<Message> messages = sqsClient.receiveMessage(receiveMessageRequest).messages();

            for(Message message:messages)
            {
                LocalDate date = LocalDate.now(ZoneOffset.UTC);


                String s3key = "raw/year=" + date.getYear() + "/month=" + String.format("%02d", date.getMonthValue()) + "/day=" + String.format("%02d", date.getDayOfMonth()) + "/" + message.messageId() + ".json";
                String messageBody = message.body();

                try
                {
                    PutObjectRequest request = PutObjectRequest.builder().bucket(bucketName).key(s3key).contentType("application/json").build();
                    PutObjectResponse response = s3Client.putObject(request, RequestBody.fromString(messageBody, StandardCharsets.UTF_8));

                    if(response.sdkHttpResponse().isSuccessful())
                    {
                        //Delete message from queue if successfully added to s3
                        DeleteMessageRequest deleteMessageRequest = DeleteMessageRequest.builder().queueUrl(queueUrl).receiptHandle(message.receiptHandle()).build();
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
        catch(Exception exception)
        {
            exception.printStackTrace();
        }
    }
}