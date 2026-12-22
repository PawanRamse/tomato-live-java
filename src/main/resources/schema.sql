PRAGMA journal_mode=WAL;
CREATE TABLE IF NOT EXISTS actors(
 n INTEGER PRIMARY KEY, id TEXT UNIQUE NOT NULL, role TEXT NOT NULL, capacity INTEGER, lat REAL, lng REAL, seen REAL
);
CREATE VIRTUAL TABLE IF NOT EXISTS geo USING rtree(n, south, north, west, east);
CREATE TABLE IF NOT EXISTS orders(
 id TEXT PRIMARY KEY, customer_id TEXT REFERENCES actors(id), restaurant_id TEXT REFERENCES actors(id),
 total INTEGER NOT NULL CHECK(total>0), lat REAL, lng REAL, status TEXT NOT NULL,
 paid INTEGER DEFAULT 0, rider_id TEXT REFERENCES actors(id), created REAL, updated REAL,
 idem TEXT, payload TEXT, UNIQUE(customer_id,idem)
);
CREATE INDEX IF NOT EXISTS active ON orders(rider_id,status);
CREATE TABLE IF NOT EXISTS payments(id TEXT PRIMARY KEY, order_id TEXT UNIQUE REFERENCES orders);
CREATE TABLE IF NOT EXISTS jobs(order_id TEXT PRIMARY KEY REFERENCES orders, due REAL);
CREATE INDEX IF NOT EXISTS schedule ON jobs(due);
CREATE TABLE IF NOT EXISTS offers(
 id TEXT PRIMARY KEY, order_id TEXT REFERENCES orders, rider_id TEXT REFERENCES actors(id),
 expires REAL, state TEXT
);
CREATE UNIQUE INDEX IF NOT EXISTS exclusive ON offers(order_id) WHERE state IN ('open','won');
CREATE INDEX IF NOT EXISTS reservations ON offers(rider_id,state,expires);
CREATE INDEX IF NOT EXISTS history ON offers(order_id,rider_id,expires);
