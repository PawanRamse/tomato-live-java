# Day 1 - Project Setup and API Testing

## Project
Tomato Live - Order Dispatch and Live Tracking Backend

## Technologies
- Java 21
- Spring Boot
- Spring JDBC
- SQLite
- JWT Authentication
- Maven
- Swagger UI

## Work Completed
- Configured the project in IntelliJ IDEA.
- Successfully started the Spring Boot application.
- Accessed Swagger API documentation.
- Created test customers, restaurants and riders.
- Authenticated using JWT.
- Successfully placed a food order.
- Received HTTP 201 Created.
- Verified order status and total amount.
- Configured Git and verified ignored files.

## API Testing Results

| API | Result |
|-----|--------|
| POST /api/eval/actors | Successful |
| POST /api/orders | 201 Created |

## Concepts Learned
- REST API architecture
- HTTP request and response handling
- JWT authentication
- Idempotency keys
- Database transactions
- Git version control

## Next Steps
- Payment webhook verification
- Order state machine testing
- Exception handling
- Concurrency testing