# TrustDrop — Software Requirements Specification (SRS)

**Version:** 1.0  
**Project:** TrustDrop  
**Status:** Initial specification  
**Platforms:** Android mobile (primary), Android TV (planned), desktop (future)

## 1. Project Overview

TrustDrop is a trusted-person-based file-sharing application. It allows users to share files between their own devices, friends, family members and groups without repeatedly pairing devices for every transfer.

The application aims to make file sharing as simple as selecting a contact and sending a file.

TrustDrop will use existing file-transfer technology rather than developing a transfer protocol from scratch. PairDrop is the selected starting point, subject to source-code and compatibility assessment.

## 2. Project Objectives

- Make file sharing simple and fast.
- Give every user a persistent identity.
- Allow users to add trusted people.
- Support multiple devices under one account.
- Support groups for sharing with multiple people.
- Support large file transfers without arbitrary application-level size restrictions.
- Prefer direct device-to-device transfer when possible.
- Provide a secure fallback when direct transfer is unavailable.
- Support Android phones and Android TV.
- Provide a clean, modern interface with light and dark themes.

## 3. User Identity and Account Requirements

### 3.1 Automatic Username Generation

When a user creates an account, TrustDrop automatically generates a unique username.

Example:
- @swiftfox_4827
- @bluefalcon_1935
- @silenttiger_8271

Users can change their username later.

Requirements:
- Generated usernames must be unique.
- Users must be able to edit their username.
- The system must validate username availability.
- Each account must have a permanent internal User ID.
- Changing a username must not break existing friendships, groups or device associations.

### 3.2 Multiple Devices

One account can have multiple registered devices.

Examples:
- Personal Android phone
- Android TV
- Laptop
- Secondary phone

Each device must have:
- Unique Device ID
- Device name
- Device type
- Online/offline status
- Device registration date
- Device security credentials

Users can rename their devices.

## 4. Contacts and Trust Management

### 4.1 Adding Friends

Users can add other users through:
- QR code
- Invite link
- Username search
- Invitation code

A user must approve a friend request before a trusted relationship is established.

### 4.2 Contact Nicknames

Users can assign custom names to contacts.

Example:
- Actual username: @swiftfox_4827
- Local contact name: College Friend

Custom names are visible only to the user who created them.

### 4.3 Trust Permissions

Each contact can have an independent transfer permission:

- Always accept: Automatically accept permitted incoming transfers.
- Ask every time: Show an incoming transfer request.
- Block: Reject transfers from that contact.

Users must be able to revoke trust at any time.

## 5. Groups

Users can create groups such as:
- College Friends
- Family
- Project Team
- Home Devices

Group features:
- Create and rename groups.
- Add or remove members.
- Set a group image or icon.
- Share files with the entire group.
- Select individual recipients within a group.
- Leave or delete groups.
- Display member and device availability.

Group membership must not automatically grant unrestricted access to every device. Transfer permissions remain subject to individual security policies.

## 6. File Transfer Requirements

### 6.1 Supported Transfer Types

The application should support:
- Images
- Videos
- Audio files
- Documents
- APK files
- ZIP and archive files
- Other file types supported by the operating system

### 6.2 Transfer Methods

TrustDrop should use the following transfer preference:

1. Direct local network transfer when devices are on the same network.
2. Internet-based peer-to-peer transfer when direct connectivity is possible.
3. TURN relay when direct peer-to-peer connectivity fails.
4. Optional encrypted cloud inbox for queued delivery when the receiver is offline.

The final implementation must be based on the audited capabilities of the selected transfer engine.

### 6.3 Transfer Features

- Send files to one person.
- Send files to multiple people.
- Send files to groups.
- Send multiple files together.
- Display transfer progress.
- Show transfer speed.
- Show estimated remaining time where measurable.
- Pause and resume transfers where supported.
- Cancel transfers.
- Verify file integrity using SHA-256.
- Show transfer history.
- Notify users about incoming and completed transfers.

### 6.4 File Size

TrustDrop should avoid arbitrary application-level file size limits.

Actual transfer limits depend on:
- Available storage.
- Device filesystem.
- Network stability.
- Browser or platform APIs.
- Relay provider limits.
- Cloud storage limits, if used.

Large-file transfer must be tested using chunking or streaming rather than loading entire files into memory.

## 7. Application Screens

### 7.1 Splash Screen

Purpose:
- Display the TrustDrop logo.
- Initialize application services.
- Check authentication and device registration.

### 7.2 Welcome / Onboarding Screen

Elements:
- TrustDrop logo.
- Short introduction.
- Create account / Continue options.
- Explain how trusted sharing works.

### 7.3 Home Screen

Main navigation:
- Chats/Contacts
- Groups
- Transfers
- Profile

Home screen content:
- Search bar.
- Recently used contacts.
- Favourite contacts.
- Online contacts.
- Recent transfer activity.
- Add contact button.

### 7.4 Contacts Screen

Features:
- Contact list.
- Search contacts.
- Online/offline indicators.
- Custom contact names.
- Add contact action.
- Contact detail view.

### 7.5 Add Contact Screen

Options:
- Scan QR code.
- Display my QR code.
- Search username.
- Enter invitation code.
- Share invite link.

### 7.6 Contact Details Screen

Display:
- Contact display name.
- Username.
- Profile image.
- Registered devices.
- Device availability.
- Transfer permission.
- Remove contact.
- Block contact.

### 7.7 Device Selection Screen

Display all available devices belonging to a selected contact.

Example:
- Goutham's Phone — Online
- Goutham's Android TV — Offline
- Goutham's Laptop — Online

Users can select one or more devices if permitted.

### 7.8 Groups Screen

Features:
- Group list.
- Create group.
- Group icons.
- Member count.
- Online member indicators.

### 7.9 Group Details Screen

Display:
- Group name.
- Group image.
- Members.
- Add/remove members.
- Group sharing.
- Group settings.

### 7.10 Send File Screen

Features:
- File picker.
- Image/video/document filters.
- Multiple file selection.
- Selected recipient list.
- Send button.

### 7.11 Incoming Transfer Screen

Display:
- Sender identity.
- Sender device.
- File name.
- File type.
- File size.
- Accept and reject actions.

### 7.12 Active Transfers Screen

Display:
- Current uploads.
- Current downloads.
- Progress bars.
- Transfer speed.
- Pause/resume.
- Cancel.

### 7.13 Transfer History Screen

Display:
- Sent files.
- Received files.
- Date and time.
- Sender/recipient.
- Transfer result.

### 7.14 Notifications Screen

Display:
- Friend requests.
- Incoming transfer requests.
- Transfer completion.
- Device status notifications.
- Group invitations.

### 7.15 Profile Screen

Display:
- Profile picture.
- Username.
- Edit username.
- Account ID.
- Registered devices.
- QR code.
- Account settings.

### 7.16 Device Management Screen

Features:
- List registered devices.
- Rename devices.
- Remove devices.
- Revoke lost-device access.
- View device type and last active time.

### 7.17 Settings Screen

Sections:
- Appearance.
- Privacy.
- Security.
- Transfer settings.
- Storage.
- Notifications.
- About.

## 8. UI and Theme Requirements

### 8.1 Design Direction

TrustDrop should have a modern, clean, minimal interface.

Design principles:
- Simple navigation.
- Clear visual hierarchy.
- Minimal unnecessary animations.
- Large touch targets.
- Consistent icons.
- Readable typography.
- Responsive layouts.

### 8.2 Colour Palette

Initial proposed palette:

**Primary**
- Deep Indigo: #4F46E5
- Primary Dark: #3730A3
- Accent: #818CF8

**Light Theme**
- Background: #F8FAFC
- Surface: #FFFFFF
- Primary Text: #0F172A
- Secondary Text: #64748B
- Border: #E2E8F0

**Dark Theme**
- Background: #0B1120
- Surface: #151E2E
- Elevated Surface: #1E293B
- Primary Text: #F8FAFC
- Secondary Text: #94A3B8
- Border: #334155

**Status Colours**
- Online: #22C55E
- Offline: #94A3B8
- Warning: #F59E0B
- Error: #EF4444
- Transfer Success: #16A34A

### 8.3 Theme Modes

- Light mode.
- Dark mode.
- Follow system theme.

### 8.4 Typography

Use a clean sans-serif font.

Suggested:
- Roboto for native Android consistency.
- Material 3 typography scale.

### 8.5 Android TV Design

TV interface must support:
- D-pad navigation.
- Focus indicators.
- Large text.
- Large buttons.
- Remote-control navigation.
- QR-based phone-to-TV pairing.
- Clear transfer status.

## 9. Security Requirements

- Each device must have its own cryptographic identity.
- Private keys must be stored securely.
- Android Keystore should be used where applicable.
- Authentication must be required for account-sensitive actions.
- All communication must use encrypted transport.
- File integrity should be verified.
- Users must be able to revoke device access.
- Blocked users must not initiate transfers.
- Incoming file permissions must be enforced.
- Username changes must not alter cryptographic identity.

## 10. Non-Functional Requirements

### Performance
- Lightweight application.
- Efficient memory usage.
- Streaming or chunked file transfers.
- Responsive user interface.

### Reliability
- Recover gracefully from network interruptions.
- Display clear transfer errors.
- Resume supported interrupted transfers.
- Avoid corrupted file completion.

### Usability
- Minimal steps to send a file.
- Easy contact management.
- Simple onboarding.
- Accessible controls.

### Compatibility
- Android phones.
- Android TV.
- Future desktop clients.

## 11. Out of Scope for Initial Release

- Public social media feed.
- Messaging platform.
- Video calling.
- Public file hosting.
- Unrestricted anonymous file sharing.

These may be considered in future releases.

## 12. Acceptance Criteria

The first usable release should demonstrate:

1. A user can register and receive a generated username.
2. A user can edit their username.
3. A user can register multiple devices.
4. Two users can add each other.
5. Trusted contacts remain available after restarting the app.
6. Users can create groups.
7. Users can send files to contacts and groups.
8. Transfers show meaningful progress.
9. Incoming transfers follow the selected permission policy.
10. Users can revoke access to a device or contact.
11. Light and dark themes work consistently.
12. File integrity is verified after transfer.