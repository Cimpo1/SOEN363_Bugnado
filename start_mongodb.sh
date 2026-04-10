#!/usr/bin/env bash
# start_mongodb.sh – Launch local MongoDB for SOEN 363 Phase II
# Usage: ./start_mongodb.sh

MONGOD=/tmp/mongodb-macos-aarch64-8.0.6/bin/mongod
DATA_DIR=~/mongodb-data/db
LOG_DIR=~/mongodb-data/log
PORT=27017

mkdir -p "$DATA_DIR" "$LOG_DIR"

if pgrep -f "mongod.*--port $PORT" >/dev/null 2>&1; then
    echo "MongoDB is already running on port $PORT."
else
    "$MONGOD" \
        --dbpath "$DATA_DIR" \
        --logpath "$LOG_DIR/mongod.log" \
        --port "$PORT" \
        --fork
    echo "MongoDB started. Logs: $LOG_DIR/mongod.log"
fi

echo ""
echo "Connect with:"
echo "  python3 -c \"from pymongo import MongoClient; c=MongoClient(); print(c.mimic_iii.patients.count_documents({}))\""
echo ""
echo "To run Phase 2 queries:"
echo "  (requires mongosh – see https://www.mongodb.com/try/download/shell)"
echo "  mongosh mimic_iii queries_phase2.js"
