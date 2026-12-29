# The k3s HelmCharts that install OgCloud and its dependencies (D-0159, D-0156): every one is applied at once, and
# the chart's own ordering makes them converge. k3s's helm-controller runs them from its namespace.

locals {
  deps      = yamldecode(file(coalesce(var.platform_deps_file, "${path.module}/../../../platform-deps.yaml")))
  namespace = yamldecode(file(coalesce(var.namespace_file, "${path.module}/../../../namespace.yaml")))

  helm_namespace = "kube-system"
  values_secret  = "ogcloud-values"

  charts    = [for chart in local.deps.charts : chart if try(chart.when, null) == null || var.monitoring]
  manifests = [for manifest in local.deps.manifests : manifest if try(manifest.when, null) == null || var.monitoring]

  # A chart's HelmChart, and so its release, may need another name on a target.
  release_names = { for chart in local.charts : chart.name => try(chart.names[var.target], chart.name) }

  # Each chart's values go in valuesContent and its target's in values, which Helm reads as a second values file and
  # deep-merges on top, as Tilt does for minikube.
  platform_charts = {
    for chart in local.charts : chart.name => {
      apiVersion = "helm.cattle.io/v1"
      kind       = "HelmChart"
      metadata   = { name = local.release_names[chart.name], namespace = local.helm_namespace }
      spec = merge(
        {
          repo            = chart.repository
          chart           = chart.chart
          version         = chart.version
          targetNamespace = chart.namespace
          createNamespace = true
          timeout         = var.timeout
          failurePolicy   = var.failure_policy
        },
        { for key in try(chart.values, null) == null ? [] : ["valuesContent"] : key => yamlencode(chart.values) },
        { for key in try(chart.targets[var.target], null) == null ? [] : ["values"] : key => chart.targets[var.target] },
      )
    }
  }

  # k3s's helm-controller passes a HelmChartConfig's values after its HelmChart's, so these override both layers above.
  chart_configs = {
    for name, values in var.chart_values : name => {
      apiVersion = "helm.cattle.io/v1"
      kind       = "HelmChartConfig"
      metadata   = { name = lookup(local.release_names, name, name), namespace = local.helm_namespace }
      spec       = { valuesContent = values }
    }
  }

  # Bootstrap imports the seed into Infisical and deletes it (D-0114); a later apply that brings it again is imported
  # only when it changed.
  seed = {
    apiVersion = "v1"
    kind       = "Secret"
    type       = "Opaque"
    metadata   = { name = "ogcloud-seed", namespace = local.namespace.metadata.name }
    stringData = var.seed
  }

  # Every manifest that is not OgCloud's own, by file name.
  platform_documents = merge(
    { for name, manifest in data.http.manifest : "manifest-${name}.yaml" => manifest.response_body },
    { for name, chart in local.platform_charts : "helmchart-${name}.yaml" => yamlencode(chart) },
    { for name, config in local.chart_configs : "helmchartconfig-${name}.yaml" => yamlencode(config) },
  )

  # A hash as OgCloud's last values file, so that helm-controller upgrades the release and bootstrap runs: with a
  # changed seed to import it (D-0188), with any other changed document to delete the seed that came with it.
  values = concat(
    var.ogcloud_values,
    length(var.seed) > 0 ? [yamlencode({ bootstrap = { seedChecksum = sha256(jsonencode([var.seed, local.platform_documents])) } })] : [],
  )
  value_keys = [for index in range(length(local.values)) : "values-${index}.yaml"]

  ogcloud_values = {
    apiVersion = "v1"
    kind       = "Secret"
    type       = "Opaque"
    metadata   = { name = local.values_secret, namespace = local.helm_namespace }
    data       = zipmap(local.value_keys, [for values in local.values : base64encode(values)])
  }

  ogcloud = {
    apiVersion = "helm.cattle.io/v1"
    kind       = "HelmChart"
    metadata   = { name = "ogcloud", namespace = local.helm_namespace }
    spec = merge(
      {
        targetNamespace = local.namespace.metadata.name
        timeout         = var.timeout
        failurePolicy   = var.failure_policy
        valuesSecrets   = [{ name = local.values_secret, keys = local.value_keys }]
      },
      var.ogcloud_chart.content != null
      ? tomap({ chartContent = var.ogcloud_chart.content })
      : tomap({ chart = var.ogcloud_chart.chart, version = var.ogcloud_chart.version }),
    )
  }
}

locals {
  # Every manifest to apply at once, by file name.
  documents = merge(
    {
      # Its name sorts first, so it exists before a chart's first pod, which takes the default class only then (D-0299).
      "cluster-priority-class.yaml" = file("${path.module}/../../../priority-class.yaml")
      "namespace.yaml"              = yamlencode(local.namespace)
      # Traefik's chart binds its role in it (D-0376).
      "namespace-edge.yaml" = file("${path.module}/../../../edge-namespace.yaml")
    },
    local.platform_documents,
    { "ogcloud-values.yaml" = yamlencode(local.ogcloud_values), "helmchart-ogcloud.yaml" = yamlencode(local.ogcloud) },
    length(var.seed) > 0 ? { "ogcloud-seed.yaml" = yamlencode(local.seed) } : {},
  )
}

data "http" "manifest" {
  for_each = { for manifest in local.manifests : manifest.name => manifest }

  url = each.value.url

  lifecycle {
    postcondition {
      condition     = self.status_code == 200 && sha256(self.response_body) == each.value.sha256
      error_message = "${each.value.url} does not match the sha256 that platform-deps.yaml pins."
    }
  }
}
