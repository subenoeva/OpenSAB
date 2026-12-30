package com.opensab.sab.session.projection

class ProjectionTimeoutException(message: String) : Exception(message)

/** Something newer took the place of this frame. Nothing is wrong with the cluster. */
class ProjectionSupersededException(message: String) : Exception(message)

class ProjectionRejectedException(
    val status: Int,
    val errorPosition: Int? = null
) : Exception("Projection frame rejected by BTU: status=$status, errorPosition=$errorPosition")
