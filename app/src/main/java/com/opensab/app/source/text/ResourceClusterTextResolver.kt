package com.opensab.app.source.text

import com.opensab.cluster.text.ClusterTextResolver
import com.opensab.cluster.text.ClusterToken
import com.opensab.cluster.text.WeatherCaptionResolver
import com.opensab.domain.weather.WmoCaption

/** [ClusterTextResolver] and [WeatherCaptionResolver] over `Context.getString`, in the language of the cluster. */
class ResourceClusterTextResolver(private val context: ClusterContext) : ClusterTextResolver, WeatherCaptionResolver {

    override fun resolve(token: ClusterToken): String = context.current().getString(token.string())

    override fun resolve(caption: WmoCaption): String = context.current().getString(caption.string())
}
