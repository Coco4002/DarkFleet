# DarkFleet

DarkFleet follows tanker and cargo traffic in the Gulf of Finland and the Baltic Sea live and points out behaviour worth a closer look: ships that stop transmitting, wait offshore, meet other ships at sea or report a changed identity. An AI agent goes through these detections every morning, weighs the possible explanations and proposes what to do; an analyst decides.

Live: **https://darkfleet.duckdns.org**. The map is open to everyone. Detections, cases and the daily brief need an analyst login.

Detections are observations, not accusations. Most have an ordinary explanation, such as a stretch of water no receiver covers.

## How it works

```mermaid
flowchart TB
    A1["adapter-aisstream<br/>WebSocket · Baltic"] --> K
    A2["adapter-digitraffic<br/>MQTT · Gulf of Finland"] --> K
    A3["adapter-replay<br/>recorded data · development"] -.-> K
    K[["Kafka"]]
    K <--> TD["track-detection-service<br/>Kafka Streams"]
    K <--> VI["vessel-intelligence<br/>only writer of PostgreSQL"]
    K --> GW["map-gateway<br/>public, read-only"]
    GW -- "track history" --> VI
    MCP["mcp-server"] -- "read + propose" --> VI
    AG["agent"] -- "MCP" --> MCP
    AG -- "model requests" --> G["Gemini"]
    WEB["web"] -- "map" --> GW
    WEB -- "analyst screens" --> VI
```

| Module | What it does | Port |
| --- | --- | --- |
| `adapter-aisstream`, `adapter-digitraffic` | One per live feed: connect, remove duplicates, convert to one message format, publish to Kafka, report feed health | 8081, 8082 |
| `adapter-replay` | Replays Danish historical AIS files on separate topics (development only) | 8083 |
| `track-detection-service` | Builds tracks and coverage per H3 cell; detects gaps, loitering, encounters and identity conflicts | 8084 |
| `vessel-intelligence` | The only service that writes the database: history, sanctions lists, detections, cases, watchlist, proposals, rules, briefs | 8086 |
| `map-gateway` | Public side of the map: live positions, ship details, seven days of history. No database access | 8088 |
| `mcp-server` | Tools for AI agents over Streamable HTTP, behind a bearer token | 8090 |
| `agent` | The daily investigation and brief | 8091 |
| `web` | React, MapLibre and deck.gl; served by Caddy, which also routes the APIs and handles HTTPS | 80, 443 |

Shared code is in `darkfleet-common` (message records, topics), `darkfleet-security` (keys, roles, login) and `darkfleet-adapter-support`.

Some choices worth knowing:

- **One writer.** Only Vessel Intelligence writes the database. The gateway and the detection service build their own state from Kafka, so they keep working while it restarts.
- **Silence is judged against coverage.** A ship that goes quiet is reported only if its feed is alive, the other feed doesn't see it either, and the area normally has reception.
- **Approved rule changes are never lost.** The change and the event announcing it are saved in the same transaction, then published to Kafka.
- **The agent proposes, a person decides.** It has no database access and works only through the MCP server. Cases, watchlist and rule changes wait for approval; the agent itself records only its "no action needed" assessments and the daily brief.

## Run it

You need Docker with about 8 GB of memory, a free [aisstream.io](https://aisstream.io) key and a free [Google AI Studio](https://aistudio.google.com) key.

```bash
cp .env.example .env          # fill in every value; the file says how to generate the keys
docker compose up -d --build
```

Open http://localhost. Ships appear within a minute. Coverage is learned from the traffic, so gaps are only reported after the system has run for a few hours.

Ports other than 80 and 443 are reachable only from the machine itself.

## API documentation

Every service with a REST API publishes its OpenAPI description at `/v3/api-docs` and a browsable version at `/swagger-ui.html` on its port, for example http://localhost:8086/swagger-ui.html for Vessel Intelligence. On the server these are not public; open an SSH tunnel to the port. Track & Detection has no API of its own, only a health check, and works entirely through Kafka.

The MCP server is at `/mcp` and needs `Authorization: Bearer <DARKFLEET_MCP_TOKEN>`:

| Tools | |
| --- | --- |
| Read | `list_events`, `get_vessel_profile`, `get_track`, `get_coverage`, `search_encounters` |
| Propose | `propose_case`, `propose_watchlist_change`, `propose_rule_change` |
| Record | `record_assessment`, `publish_daily_brief` |

## The agent

Every day at 10:15 Romanian time, just after the free Gemini quota resets, the agent takes the detections of the last 48 hours that nobody has handled yet. The 30 most important go to Gemini, which looks up the ship's profile, its track and the coverage around it before choosing one outcome: propose a case, propose a watchlist change, or record why nothing needs to be done. Fixed rules sort the rest. The day ends in a brief on the analyst screen.

If Gemini or a write fails, the detection stays open and the next run tries again, as long as it started within the last 48 hours. Text broadcast by ships, such as names and destinations, is treated as data and never as instructions.

To start a run by hand:

```bash
curl -X POST -H "X-Api-Key: $DARKFLEET_ADMIN_API_KEY" http://localhost:8091/api/v1/agent/runs
```

### Evaluation

The agent is compared with the fixed rules on the same cases. No public dataset says whether a ship switched off its transmitter on purpose, so a case is labelled by what can be checked: the most likely explanation, and whether an analyst should look at it.

| | Constructed cases (20) | | Real detections (30) | |
| --- | --- | --- | --- | --- |
| | Agent | Rules | Agent | Rules |
| Right explanation | 75% | 90% | 63% | 50% |
| Right on "should an analyst look?" | 100% | 95% | 90% | 83% |
| Needless proposals | 0 | 1 | 2 | 4 |
| Missed cases | 0 | 0 | 1 of 2 | 1 of 2 |

Measured on 12 December 2026 with `gemini-3.5-flash-lite`. On real detections the agent did somewhat better than the rules, with half the needless proposals. This is a small, exploratory comparison: only 2 of the 30 real detections needed a look, results change from run to run, and one line about comparing speeds was added to the agent's instructions afterwards. The real cases were recorded from the live system and labelled before any model saw them; a person has checked the six hardest labels so far. They name real ships, so they are not in this repository.

To repeat the constructed cases, with the variables from `.env` and `DARKFLEET_MCP_URL` set (it is not called):

```bash
mvn -pl agent -am package -DskipTests
java -jar agent/target/agent-0.1.0-SNAPSHOT.jar --darkfleet.agent.schedule-enabled=false \
  --darkfleet.agent.evaluation.cases=classpath:eval/constructed-cases.json \
  --darkfleet.agent.evaluation.report=evaluation-report
```

## Development

Java 25, Maven and Node 24. The tests start a real PostgreSQL in Docker, so Docker must be running.

```bash
mvn verify
cd web && npm ci && npm test && npm run build
```

GitHub Actions runs the same checks on every pull request and publishes the images from `main`.

To work with recorded data, put a file from the Danish Maritime Authority in `data/dma` and start the replay services with `docker compose --profile replay up -d`, then start the playback. They use their own topics and tables, so nothing mixes with live data.

```bash
curl -X POST -H "X-Api-Key: $DARKFLEET_ADMIN_API_KEY" -H "Content-Type: application/json" \
  -d '{"file":"aisdk-2026-11-11.zip"}' http://localhost:8083/api/v1/adapter/replay/runs
```

## Server

The whole system runs on one virtual machine with the same Compose file; setting `DARKFLEET_SITE_ADDRESS` to the domain makes Caddy fetch HTTPS certificates. To update it:

```bash
cd /opt/darkfleet
deploy/backup/backup.sh && git pull --ff-only && docker compose up -d --build
```

On the server a cron job runs `deploy/backup/backup.sh` every night; the script keeps the last 14 dumps. The cron line and the restore command are at the top of the script.

## Data sources

- Live AIS: [aisstream.io](https://aisstream.io) and [Fintraffic / digitraffic.fi](https://www.digitraffic.fi/en/marine-traffic/), licence CC BY 4.0
- Historical AIS: [Danish Maritime Authority](https://www.dma.dk/safety-at-sea/navigational-information/ais-data)
- Sanctions and shadow fleet lists: [OpenSanctions](https://www.opensanctions.org), licence CC BY-NC 4.0
- Ship photos: [Wikimedia Commons](https://commons.wikimedia.org), credited per photo
- Map: © OpenStreetMap contributors

The map is shown for a university course and is not meant for navigation.
