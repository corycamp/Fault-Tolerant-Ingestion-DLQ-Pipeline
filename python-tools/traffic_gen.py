from concurrent.futures import ThreadPoolExecutor, as_completed
from datetime import datetime, timezone
from dotenv import load_dotenv

import os
import threading
import requests
import random
import uuid
import json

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


EVENT_TYPES = ["order.created","payment.authorized","shipment.packed"]

def make_valid_event(seq:int) -> dict:
    EVENT_TYPES = ["order.created","payment.authorized","shipment.packed"]
    return {
        "event_id": f"evt-{seq:05d}-{uuid.uuid4().hex[:8]}",
        "event_type": random.choice(EVENT_TYPES),
        "payload": {"order_id": f"order-{seq:03d}", "amount": round(random.uniform(5.0,250.0),2), "currency": "USD"},
        "timestamp": datetime.now(timezone.utc).isoformat(),
    }

def make_invalid_payload(mode:str) -> bytes:
    if mode == "malformed_json":
        return b'{"event_id":"evt-bad-json","event_type":"order.created",'
    if mode == "missing_timestamp":
        return json.dumps({
            "event_id": f"evt-bad-{uuid.uuid4().hex[:8]}",
            "event_type": "order.created",
            "payload": {"amount": 19.99},
        }).encode("utf-8")
    return json.dumps({
        "event_id": f"evt-bad-{uuid.uuid4().hex[:8]}",
        "event_type": "order.created",
        "timestamp": "2026-12-31T13:50:00Z",
        "payload": "not-an-object",
    }).encode("utf-8")

def send_task(url:str, task:tuple, seen_ids: list[str], seen_lock:threading.Lock):
    print(f"task passed - {task}")
    kind, payload = task
    headers = {"Content-Type": "application/json"}

    if kind == "valid":
        event_id = payload["event_id"]
        resp = requests.post(url, json=payload, headers=headers, timeout=10)
        if resp.status_code in (200,202):
            with seen_lock:
                seen_ids.append(event_id)
        return kind, event_id, resp.status_code

    if kind == "duplicate":
        event_id = payload["event_id"]
        resp = requests.post(url, json=payload, headers=headers, timeout=10)
        return kind, event_id, resp.status_code

    resp = requests.post(url, data=payload, headers=headers, timeout=10)
    return kind, "invalid", resp.status_code

# Run batches of valid, duplicate and invalid tasks into AWS SQS
def run_batch(url:str, valid_count:int = 85, dup_count:int = 10, invalid_count:int = 5, workers:int = 8):
    seen_ids: list[str] = []
    seen_lock = threading.Lock()

    try:
        valid_tasks = [("valid",make_valid_event(i)) for i in range(1, valid_count + 1)]
        print("Starting valid tasks thread")
        with ThreadPoolExecutor(max_workers=workers) as pool:
            futures = [pool.submit(send_task,url, task, seen_ids, seen_lock) for task in valid_tasks]
            for f in as_completed(futures):
                f.result()
    except:
        print("There was a problem loading valid tasks")
        raise

    mixed_tasks = []
    for i in range(dup_count):
        if seen_ids:
            dup_id = random.choice(seen_ids)
            mixed_tasks.append(("duplicate",{
                "event_id":dup_id,
                "event_type": EVENT_TYPES[0],
                "timestamp": datetime.now(timezone.utc).isoformat(),
                "payload":{"order_id":f"order-{i:03d}","amount":42.5,"currency":"USD"}
            }))
    
    modes = ["malformed_json", "missing_timestamp", "wrong_payload_type"]
    for i in range(invalid_count):
        mixed_tasks.append(("invalid",make_invalid_payload(modes[i % len(modes)])))

    random.shuffle(mixed_tasks)
    results = []
    try:
        with ThreadPoolExecutor(max_workers=workers) as pool:
            futures = [pool.submit(send_task,url, task, seen_ids, seen_lock) for task in mixed_tasks]
            for f in as_completed(futures):
                results.append(f.result())
    except:
        print("There was a problem loading mixed tasks")
        raise
    return results



if __name__ == "__main__":
    try:
        EVENT_GATEWAY_URL = os.getenv('EVENT_URL')
        print(f"URL: {EVENT_GATEWAY_URL}")
        run_batch(EVENT_GATEWAY_URL)
    except Exception as exc:
        print(f"Failed to run batch: {exc}")
