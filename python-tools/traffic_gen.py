from threading import Thread
from time import sleep
import os
import requests
from dotenv import load_dotenv

load_dotenv()

# module will carry out three different types of payload call
# 1. Clean call with distinct eventIds
# 2. Duplicate calls with similar eventIds
# 3. Poison calls with incorrect payload


#   payload_example = {
#       event_id:s tring,
#       event_type: string,
#       payload:{
#           order_id: string,
#           amount: double,
#           currency: string
#       },
#       timestamp: string
#   }


def clean_traffic_call():
    payload = {
        "event_id": "event-id-1",
        "event_type": "test",
        "payload": {"order_id": "order-id-1", "amount": 49.99, "currency": "USD"},
        "timestamp": "test-time-stamp",
    }

    url = os.getenv("API_URL")
    print(url)
    if len(url) > 0:
        try:
            post_response = requests.post(url, json=payload, timeout=10)
            print(post_response.status_code, post_response.text)
            post_response.close()
        except:
            print("Issue making post")
    else:
        print("No url found")


def duplicate_traffic_call():
    pass


def poison_traffic_call():
    pass


def main():
    clean_traffic_call()


main()
