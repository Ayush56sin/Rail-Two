# LOCO railway ticketing

LOCO is a local railway booking simulator built with Spring Boot, Angular and PostgreSQL. Explore 135 stations across India, compare direct and connecting journeys, hold seats and try a simulated payment or refund.

**Use fictional passenger details.** Schedules, fares, payments and QR tickets are simulated. Tickets cannot be used for travel.

## Try it locally

Follow the [Windows quick start](LOCO.md#windows-quick-start) to build the app and launch the dedicated database. Try New Delhi to Jaipur for a direct journey or Borivali to Pune via Dadar for a connection.

## Explore the project

- [Passenger app and setup](LOCO.md) covers profiles, bookings, Android setup and release requirements.
- [Travel tools](docs/travel.md) covers S2 geofencing, LOCO-TRACE, dynamic QR and Journey Guardian.
- [Operations](docs/operations.md) covers LOCO Assist, synthetic fraud detection, the security lab and operator dashboard.
- [Requirements](docs/SRS.md), [architecture](docs/architecture.md), [database](docs/database.md) and [algorithms](docs/algorithms.md) explain the design.

The Spring Boot API lives in `backend/`. The web app and Android app share one Angular frontend in `frontend/`. Capacitor packages the same web build for Android.
