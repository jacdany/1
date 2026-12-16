package com.camcast.app

import org.eclipse.paho.client.mqttv3.IMqttActionListener
import org.eclipse.paho.client.mqttv3.IMqttActionToken
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken
import org.eclipse.paho.client.mqttv3.IMqttToken
import org.eclipse.paho.client.mqttv3.MqttAsyncClient
import org.eclipse.paho.client.mqttv3.MqttCallbackExtended
import org.eclipse.paho.client.mqttv3.MqttConnectOptions
import org.eclipse.paho.client.mqttv3.MqttMessage
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import org.json.JSONObject

/**
 * Tiny MQTT-over-WSS signaling client.
 * Topic layout (identical to the web app):
 *   camcast/v1/<ROOM>/in   -> messages towards the caster (hello, answer, bye)
 *   camcast/v1/<ROOM>/out  -> messages from the caster (offer, bye)
 */
class MqttSignal(
    private val room: String,
    role: String,
    private val onMessage: (JSONObject) -> Unit,
    private val onState: (String) -> Unit
) {
    private var client: MqttAsyncClient? = null
    private var brokerIdx = 0

    private val brokers = listOf(
        "wss://broker.emqx.io:8084/mqtt",
        "wss://test.mosquitto.org:8081/mqtt",
        "wss://broker.hivemq.com:8884/mqtt"
    )

    private val listenTopic = "camcast/v1/$room/" + if (role == "cast") "in" else "out"
    private val pubTopic = "camcast/v1/$room/" + if (role == "cast") "out" else "in"

    fun connect() {
        brokerIdx = 0
        tryBroker()
    }

    private fun tryBroker() {
        if (brokerIdx >= brokers.size) {
            onState("signaling failed — no broker reachable")
            return
        }
        val url = brokers[brokerIdx]
        onState("signaling: " + url.removePrefix("wss://").substringBefore('/') + " …")
        try {
            val id = "camcast-" + (100000..999999).random()
            val c = MqttAsyncClient(url, id, MemoryPersistence())
            client = c
            c.setCallback(object : MqttCallbackExtended {
                override fun connectComplete(reconnect: Boolean, serverURI: String) {
                    try {
                        c.subscribe(listenTopic, 1)
                        onState("signaling ok")
                    } catch (e: Exception) {
                        onState("subscribe failed: ${e.message}")
                    }
                }

                override fun connectionLost(cause: Throwable?) {
                    onState("signaling lost — reconnecting …")
                }

                override fun messageArrived(topic: String?, message: MqttMessage?) {
                    val txt = message?.toString() ?: return
                    try {
                        onMessage(JSONObject(txt))
                    } catch (_: Exception) {
                    }
                }

                override fun deliveryComplete(token: IMqttDeliveryToken?) {}
            })
            val opts = MqttConnectOptions().apply {
                isAutomaticReconnect = true
                isCleanSession = true
                keepAliveInterval = 30
                connectionTimeout = 8
            }
            c.connect(opts, null, object : IMqttActionListener {
                override fun onSuccess(asyncActionToken: IMqttActionToken?) {}

                override fun onFailure(asyncActionToken: IMqttActionToken?, exception: Throwable?) {
                    try {
                        c.close(true)
                    } catch (_: Exception) {
                    }
                    brokerIdx++
                    tryBroker()
                }
            })
        } catch (e: Exception) {
            brokerIdx++
            tryBroker()
        }
    }

    fun publish(obj: JSONObject) {
        val c = client ?: return
        try {
            val m = MqttMessage(obj.toString().toByteArray(Charsets.UTF_8))
            m.qos = 1
            c.publish(pubTopic, m)
        } catch (_: Exception) {
        }
    }

    fun close() {
        val c = client ?: return
        client = null
        try {
            c.disconnect().waitForCompletion(1000)
        } catch (_: Exception) {
        }
        try {
            c.close(true)
        } catch (_: Exception) {
        }
    }
}
