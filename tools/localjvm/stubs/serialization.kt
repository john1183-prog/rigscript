package kotlinx.serialization

/** Local-only stand-in: lets the pure data classes compile without the serialization plugin. */
annotation class Serializable(val with: kotlin.reflect.KClass<*> = Any::class)

/** Local-only stand-in for the property that is not serialized. */
annotation class Transient
