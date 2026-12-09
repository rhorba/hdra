/**
 * Users (story 3.0): the directory of everyone who has signed in. Each caller is recorded from their token on REST
 * requests and on the WebSocket auth frame; clients search it by name to start chats, and messaging refuses ids it has
 * never seen (security doc §1).
 */
package ma.hdra.users;
