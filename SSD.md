# TrustDrop — Software Design Document (SDD)

**Version:** 1.0  
**Project:** TrustDrop  
**Architecture Status:** Proposed; implementation details subject to PairDrop source audit.

## 1. Introduction

TrustDrop is designed as a trusted-contact-based file-sharing system built around persistent user identities, registered devices, groups and secure file transfers.

The project will extend existing file-transfer technology instead of implementing a complete transfer protocol from scratch.

Selected starting project: PairDrop.

Repository: https://github.com/schlagmichdoch/PairDrop

Before integrating it, the source code, licence, platform compatibility, transfer limits, security model and maintenance status must be reviewed.

## 2. High-Level Architecture

The proposed architecture contains five main layers:

1. Client applications.
2. Identity and account backend.
3. Contact and group management.
4. Signalling and connection management.
5. File transfer infrastructure.

### Architecture Diagram

```text
                  TRUSTDROP CLIENTS
        ┌────────────┬──────────────┐
        │ Android    │ Android TV  │
        │ App        │ App         │
        └─────┬──────┴──────┬───────┘
              │             │
              └──────┬──────┘
                     │
              TRUSTDROP BACKEND
          ┌──────────┼───────────┐
          │          │           │
       Accounts   Contacts     Groups
          │          │           │
          └──────────┼───────────┘
                     │
              SIGNALLING SERVICE
                     │
             CONNECTION NEGOTIATION
                     │
          ┌──────────┼────────────┐
          │          │            │
       Local LAN   WebRTC       TURN Relay
          │       P2P Path      Fallback
          └──────────┼────────────┘
                     │
                FILE TRANSFER
                     │
              RECEIVER DEVICE
```

This is a conceptual architecture, not a claim that PairDrop currently implements every component.

## 3. Technology Stack

### Android Application

- Language: Kotlin.
- UI: Jetpack Compose.
- Design system: Material 3.
- Local database: Room.
- Secure credentials: Android Keystore.
- Background work: WorkManager where appropriate.
- Notifications: Firebase Cloud Messaging, if selected.

### Android TV

- Kotlin.
- Jetpack Compose for TV or an appropriate TV-compatible Compose interface.
- D-pad navigation.
- QR-based device registration.

TV-specific background execution and receiving behaviour must be validated on actual devices.

### Transfer Layer

Primary candidate:
- PairDrop source code and its existing transfer implementation.

Potential supporting technologies, subject to source audit:
- WebRTC Data Channels.
- WebSocket signalling.
- ICE connection negotiation.
- STUN.
- TURN.
- coturn as a possible self-hosted TURN server.

The project must reuse the existing PairDrop transfer components wherever practical and avoid creating a parallel transfer engine without a technical reason.

### Backend

Proposed:
- Node.js or another backend runtime compatible with the audited transfer project.
- REST API for account and management operations.
- WebSocket for real-time presence and signalling.
- PostgreSQL for persistent account data.

The final backend stack should be selected after examining PairDrop's actual code and deployment model.

## 4. Main Application Modules

### 4.1 Authentication Module

Responsibilities:
- User registration.
- User authentication.
- Session management.
- Account recovery.
- Username generation.

### 4.2 Username Module

Responsibilities:
- Generate random usernames.
- Check uniqueness.
- Validate username changes.
- Enforce naming rules.

Important:
User ID must remain permanent even when the username changes.

### 4.3 Device Management Module

Responsibilities:
- Register new devices.
- Generate device identity.
- Store device metadata.
- Rename devices.
- Remove devices.
- Revoke device credentials.

Each device must have a unique Device ID.

### 4.4 Contact Management Module

Responsibilities:
- Send friend requests.
- Accept or reject requests.
- Remove contacts.
- Block users.
- Set custom contact nicknames.
- Store transfer permissions.

### 4.5 Group Management Module

Responsibilities:
- Create groups.
- Add members.
- Remove members.
- Update group details.
- Manage group membership permissions.

### 4.6 Presence Module

Responsibilities:
- Track online devices.
- Track offline devices.
- Update last-seen status.
- Notify clients about presence changes.

Presence must be treated as temporary information, not a security credential.

### 4.7 Signalling Module

Responsibilities:
- Find the intended receiving device.
- Exchange connection negotiation information.
- Coordinate direct connection attempts.
- Support fallback connection negotiation.

### 4.8 File Transfer Module

Responsibilities:
- Initiate transfer.
- Negotiate connection.
- Transfer data.
- Report progress.
- Handle interruption.
- Resume when supported.
- Verify integrity.
- Report completion.

The PairDrop-derived transfer implementation is the starting point for this module.

### 4.9 Notification Module

Responsibilities:
- Friend request notifications.
- Group invitations.
- Incoming transfer notifications.
- Transfer completion notifications.
- Device status notifications.

### 4.10 Transfer History Module

Responsibilities:
- Record transfer metadata.
- Track sender and recipient.
- Record timestamps.
- Record success or failure.
- Support local history management.

History should not store the actual file contents unless a separate storage feature is introduced.

## 5. Proposed Database Design

### Users

| Field | Description |
|---|---|
| user_id | Permanent unique identifier |
| username | Unique editable username |
| display_name | Optional display name |
| profile_image | Profile image reference |
| created_at | Account creation time |

### Devices

| Field | Description |
|---|---|
| device_id | Unique device identifier |
| user_id | Associated user |
| device_name | Editable device name |
| device_type | Phone, TV, desktop |
| public_key | Device public key |
| last_seen | Last active timestamp |
| created_at | Registration timestamp |
| revoked_at | Device revocation timestamp |

### Contacts

| Field | Description |
|---|---|
| contact_id | Relationship identifier |
| owner_user_id | User who created the contact |
| contact_user_id | Other user's ID |
| nickname | Private local nickname |
| status | Pending, accepted, blocked |

### Groups

| Field | Description |
|---|---|
| group_id | Unique group identifier |
| owner_user_id | Group creator |
| group_name | Group name |
| group_image | Group image |
| created_at | Creation time |

### Group Members

| Field | Description |
|---|---|
| group_id | Group identifier |
| user_id | Member identifier |
| role | Owner, admin, member |
| joined_at | Membership timestamp |

### Transfer History

| Field | Description |
|---|---|
| transfer_id | Unique transfer identifier |
| sender_device_id | Sending device |
| receiver_device_id | Receiving device |
| file_name | File name |
| file_size | File size |
| checksum | Integrity hash |
| status | Pending, completed, failed |
| created_at | Transfer timestamp |

This is an initial logical schema. Indexes, constraints, retention and migration strategy must be defined during implementation.

## 6. Core Workflows

### 6.1 Account Registration

```text
Open Application
      ↓
Create Account
      ↓
Authenticate User
      ↓
Generate Unique Username
      ↓
Register Current Device
      ↓
Generate Device Identity
      ↓
Open Home Screen
```

### 6.2 Adding a Friend

```text
Open Add Contact
      ↓
Search Username / Scan QR
      ↓
Find User
      ↓
Send Friend Request
      ↓
Recipient Accepts
      ↓
Trusted Contact Created
      ↓
Contact Appears in List
```

### 6.3 Sending a File

```text
Open Contacts
      ↓
Select Contact
      ↓
Select Receiving Device
      ↓
Choose File
      ↓
Check Permission
      ↓
Negotiate Connection
      ↓
Attempt Direct Transfer
      ↓
If Necessary: TURN Relay
      ↓
Transfer File
      ↓
Verify SHA-256
      ↓
Display Completion
```

### 6.4 Offline Recipient

```text
Select Contact
      ↓
Check Device Availability
      ↓
Device Offline
      ↓
Offer Queue Delivery (if enabled)
      ↓
Encrypted Cloud Inbox
      ↓
Notify Receiver
      ↓
Receiver Downloads File
      ↓
Delete Expired/Delivered Copy
```

Cloud inbox delivery is an optional future capability. It requires storage, encryption, retention limits and operational cost controls.

## 7. Security Design

### 7.1 Device Identity

Each device must possess its own cryptographic keypair.

- Private key remains on the device.
- Public key can be registered with the backend.
- Device authentication must be independent of the editable username.
- Revoked devices must no longer be accepted.

### 7.2 Transport Security

- HTTPS for backend communication.
- Secure WebSocket connections.
- Encrypted peer-to-peer communication.
- Authenticated device registration.
- Secure connection negotiation.

### 7.3 File Integrity

Use SHA-256 to verify transferred content.

The receiver should verify the received data before marking the transfer complete.

### 7.4 Permission Enforcement

Permissions must be checked for:
- Contact relationship.
- Group membership.
- Device status.
- Blocked users.
- Transfer acceptance settings.

A group membership alone must not bypass individual security policies.

## 8. UI Architecture

Use a modular Jetpack Compose structure.

Proposed project organisation:

```text
trustdrop/
├── app/
├── core/
│   ├── common/
│   ├── database/
│   ├── network/
│   ├── security/
│   ├── design/
│   └── transfer/
├── feature/
│   ├── onboarding/
│   ├── authentication/
│   ├── home/
│   ├── contacts/
│   ├── devices/
│   ├── groups/
│   ├── filepicker/
│   ├── transfers/
│   ├── history/
│   ├── notifications/
│   ├── profile/
│   └── settings/
└── tv/
```

The exact module boundaries may change depending on the PairDrop integration strategy.

## 9. Screen Navigation

Main navigation:

```text
Home
 ├── Contacts
 │    ├── Contact Details
 │    ├── Device Selection
 │    └── Send File
 │
 ├── Groups
 │    ├── Group Details
 │    └── Group Sharing
 │
 ├── Transfers
 │    ├── Active Transfers
 │    └── Transfer History
 │
 └── Profile
      ├── Edit Profile
      ├── Device Management
      ├── Security
      └── Settings
```

## 10. UI Design System

### Brand Direction

The initial visual identity should communicate:
- Trust.
- Speed.
- Simplicity.
- Connection.
- Privacy.

### Proposed Colours

Primary: #4F46E5  
Primary Dark: #3730A3  
Accent: #818CF8

Light:
- Background: #F8FAFC
- Surface: #FFFFFF
- Text: #0F172A
- Secondary: #64748B

Dark:
- Background: #0B1120
- Surface: #151E2E
- Elevated: #1E293B
- Text: #F8FAFC
- Secondary: #94A3B8

### Theme Support

- Light.
- Dark.
- System default.

Use centralised design tokens so that colours, typography, shapes and spacing can be changed consistently.

### Component Design

Reusable components:
- ContactCard
- DeviceCard
- GroupCard
- TransferCard
- ProgressIndicator
- OnlineStatusIndicator
- PrimaryButton
- SecondaryButton
- EmptyState
- SearchBar
- AppTopBar
- BottomNavigationBar

## 11. PairDrop Integration Strategy

PairDrop is the selected starting project.

Before integration:

1. Fork the upstream repository.
2. Inspect its licence and required notices.
3. Inspect the source architecture.
4. Identify the actual transfer implementation.
5. Identify signalling and connection logic.
6. Identify supported platforms and browser requirements.
7. Identify file-size and memory limitations.
8. Run a baseline transfer test.
9. Document required modifications.
10. Create an integration plan.

The integration should preserve working transfer functionality while TrustDrop adds its identity, contacts, groups, permissions and user experience.

If a component cannot be reused directly, document the reason and evaluate the smallest compatible replacement.

### Licence Requirement

PairDrop is distributed under GPL-3.0. If TrustDrop distributes a derivative of its code, the project must comply with the applicable GPL requirements, including source-code and licence obligations. Review the actual repository licence and consult qualified legal guidance if needed.

## 12. Deployment Architecture

Initial deployment components:
- Backend API.
- Database.
- Signalling service.
- STUN service.
- TURN relay service.
- Optional push notification service.

Future deployment:
- Cloud inbox storage.
- Desktop clients.
- Additional self-hosted infrastructure.

## 13. Technical Risks

| Risk | Mitigation |
|---|---|
| PairDrop integration complexity | Audit source before implementation |
| Direct connection failures | TURN fallback |
| Large file memory usage | Streaming/chunked transfer |
| Offline receivers | Optional encrypted inbox |
| Android background restrictions | Platform-specific testing |
| TV compatibility | Dedicated TV testing |
| Device impersonation | Cryptographic device identity |
| GPL obligations | Licence compliance review |
| TURN bandwidth cost | Monitor usage and set operational policies |

## 14. Engineering Principles

- Reuse existing reliable transfer technology.
- Keep identity independent from transfer implementation.
- Keep UI independent from backend implementation.
- Keep device permissions explicit.
- Avoid unnecessary dependencies.
- Prefer modular code.
- Test actual Android devices.
- Document security-sensitive changes.
- Never claim a transfer is secure without testing the complete data path.