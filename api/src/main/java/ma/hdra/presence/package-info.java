/**
 * Presence (story 2.3): the members-only presence endpoint. Online state and last seen live in the gateway's Redis
 * route table ({@link ma.hdra.gateway.PresenceLookup}); typing travels the gateway's node channels.
 */
package ma.hdra.presence;
