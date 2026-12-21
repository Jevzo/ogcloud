variable "target" {
  description = "The install target whose `targets.<name>` values platform-deps.yaml adds to each chart, one of its `targets`, e.g. hetzner."
  type        = string
  nullable    = false
}

variable "monitoring" {
  description = "Whether the charts marked `when: monitoring` are installed (D-0025)."
  type        = bool
  default     = false
  nullable    = false
}

variable "ogcloud_chart" {
  description = "OgCloud's chart: an OCI reference with its version, or a packaged archive in base64 for clusters without a registry."
  type = object({
    chart   = optional(string)
    version = optional(string)
    content = optional(string)
  })
  nullable = false

  validation {
    condition     = (var.ogcloud_chart.content != null) != (var.ogcloud_chart.chart != null && var.ogcloud_chart.version != null)
    error_message = "Set either content, or chart and version."
  }
}

variable "ogcloud_values" {
  description = "Values files for OgCloud's chart, later ones taking precedence; they reach Helm through a Secret. The seed is no value (D-0188)."
  type        = list(string)
  default     = []
  nullable    = false
}

variable "chart_values" {
  description = "Values only the caller knows for platform charts, by chart name, as YAML; k3s applies each as a HelmChartConfig after the chart's and its target's values."
  type        = map(string)
  default     = {}
  nullable    = false

  validation {
    condition     = alltrue([for values in var.chart_values : can(keys(yamldecode(values)))])
    error_message = "Each chart_values entry is a YAML map."
  }
}

variable "seed" {
  description = "Bootstrap's seed (D-0114): Infisical's first admin and the keys only the operator brings, applied as the Secret ogcloud-seed, never as a chart value (D-0188)."
  type        = map(string)
  default     = {}
  nullable    = false
  sensitive   = true
}

variable "timeout" {
  description = "Helm's timeout per chart, in Go's form (30m0s, 1h0m0s); OgCloud's first install waits for its bootstrap hooks (D-0159)."
  type        = string
  default     = "30m0s"
  nullable    = false

  # helm-controller rewrites any other form into Go's and takes the field over, so the next server-side apply conflicts.
  validation {
    condition     = can(regex("^(?:[1-9][0-9]*h[0-5]?[0-9]m|[1-5]?[0-9]m)?[0-5]?[0-9]s$", var.timeout))
    error_message = "timeout is a duration in Go's form, such as 30m0s or 1h0m0s."
  }
}

variable "failure_policy" {
  description = "What k3s's helm-controller does after a failed install or upgrade: retry upgrades the failed release at every Job retry and never uninstalls (D-0159)."
  type        = string
  default     = "retry"
  nullable    = false

  validation {
    condition     = contains(["abort", "reinstall", "retry"], var.failure_policy)
    error_message = "failure_policy is abort, reinstall or retry."
  }
}

variable "platform_deps_file" {
  description = "The pinned third-party charts and manifests (D-0021)."
  type        = string
  default     = null
}

variable "namespace_file" {
  description = "OgCloud's release namespace, created before Strimzi binds roles in it."
  type        = string
  default     = null
}
