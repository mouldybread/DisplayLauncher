package com.tpn.displaylauncher.esphome.protocol

/**
 * The other side sent something that is not valid ESPHome protocol: a bad frame, a field that is
 * too long, a number that does not fit. The connection is closed without telling the peer why.
 */
class ProtocolException(message: String) : Exception(message)
