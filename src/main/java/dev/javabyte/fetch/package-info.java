/**
 * The one place the tool reaches the real network: downloading an archive a sample named in a
 * remote {@code jar:} link, and only when {@code network.remoteJars} is {@code on} or the
 * person answered yes. The download runs in a helper process of its own ({@link
 * dev.javabyte.fetch.RemoteFetch}), so the JVM that interprets the sample still never looks
 * up a name or opens a socket.
 */
package dev.javabyte.fetch;
