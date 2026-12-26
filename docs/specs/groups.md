# Groups

## Purpose
Create a group and manage who is in it. Baseline read from the code at v1.0.0; story 7.1 merged 2026-12-26.

## Requirements

### Requirement: Create a group
The system SHALL create a group of 2–256 known users with a title of 1–100 characters; the creator is its `ADMIN`.

#### Scenario: create
- GIVEN a signed-in user and at least one other known user
- WHEN they `POST /conversations` with type `GROUP`, a title and `memberIds`
- THEN the answer is 201 with the creator as `ADMIN` and the others as `MEMBER`

### Requirement: Change members
The system SHALL let an `ADMIN` add and remove members, and let any member remove themselves. A group keeps at least one `ADMIN` and two members.

#### Scenario: not an admin
- GIVEN a member who is not an admin
- WHEN they add or remove someone else
- THEN the answer is 403

#### Scenario: last admin leaves
- GIVEN the only admin of a group
- WHEN they remove themselves
- THEN the answer is 409 and nothing changes

#### Scenario: group of two
- GIVEN a group with two members
- WHEN one of them is removed or leaves
- THEN the answer is 409 and nothing changes

### Requirement: Learning about a change
The system SHALL send a `conversation {conversationId}` frame to every online device of the members before and after a group is created or its members or roles change. The web client SHALL refresh its conversation list on that frame, on every connect, and when a message arrives for a conversation it does not hold.

#### Scenario: added while connected
- GIVEN a connected user on any API replica
- WHEN they are added to a group, or a group is created with them
- THEN the group appears in their list without a reload or a message

#### Scenario: removed while connected
- GIVEN a connected member with the group open
- WHEN an admin removes them
- THEN the chat closes with a short notice and the group leaves their list

#### Scenario: nothing changed
- GIVEN a request that changes nothing
- WHEN it is answered
- THEN no frame is sent

#### Scenario: push fails
- GIVEN Redis is down
- WHEN a member change is saved
- THEN the request still succeeds, and the others learn of it on their next connect

### Requirement: Make an admin
The system SHALL let a group `ADMIN` make another member an `ADMIN` with `PATCH /conversations/{id}/members/{userId}` and `{role: "ADMIN"}`.

#### Scenario: make an admin
- GIVEN a group admin and a member
- WHEN the admin sends the request
- THEN the answer is 200 with the member as `ADMIN`, and their receipt cursors and join point are unchanged

#### Scenario: repeated
- GIVEN a member who is already an admin
- WHEN an admin sends the request again
- THEN the answer is 200 and nothing changes

#### Scenario: refused
- GIVEN a group
- WHEN the caller is not a member, or the target is not a member
- THEN the answer is 404
- WHEN the caller is a member but not an admin
- THEN the answer is 403
- WHEN the conversation is `DIRECT`
- THEN the answer is 409

#### Scenario: hand over and leave
- GIVEN the only admin of a group of three
- WHEN they make another member an admin and then leave
- THEN both succeed and the group keeps an admin

### Requirement: Group screens
The web app SHALL let a user create a group and manage it from an info panel opened from the group's title.

#### Scenario: create in the app
- GIVEN the Start-a-chat dialog
- WHEN the user chooses "New group", picks people, types a name and confirms
- THEN the group is created once and opens

#### Scenario: admin panel
- GIVEN a group admin
- WHEN they open the panel
- THEN they see every member with their role, and can add people, remove a member (after a confirmation), make a member an admin, and switch AI summaries

#### Scenario: member panel
- GIVEN a member who is not an admin
- WHEN they open the panel
- THEN they see the members and can only leave

#### Scenario: leaving
- GIVEN a member
- WHEN they confirm "Leave group"
- THEN the chat closes and the group is gone from their list

#### Scenario: leaving is not possible
- GIVEN the only admin, or a member of a group of two
- WHEN they open the panel
- THEN the app says why they cannot leave and, for the only admin, to make someone else an admin first

#### Scenario: the server refuses
- GIVEN any change the server refuses or that fails
- WHEN the answer arrives
- THEN the panel shows the reason and the member list shows what the server holds
