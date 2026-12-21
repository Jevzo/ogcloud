output "documents" {
  description = "Every manifest to apply at once, by file name; sensitive, since they hold the seed and OgCloud's values."
  sensitive   = true

  value = local.documents

  precondition {
    condition = alltrue([
      for entry in concat(local.deps.charts, local.deps.manifests) : contains(["monitoring"], try(entry.when, "monitoring"))
    ])
    error_message = "platform-deps.yaml knows only `when: monitoring`."
  }

  precondition {
    condition     = alltrue([for name in keys(var.chart_values) : contains(keys(local.platform_charts), name)])
    error_message = "chart_values names a chart this install leaves out: ${join(", ", setsubtract(keys(var.chart_values), keys(local.platform_charts)))}."
  }

  precondition {
    condition     = contains(local.deps.targets, var.target)
    error_message = "target ${var.target} is not one of platform-deps.yaml's targets: ${join(", ", local.deps.targets)}."
  }
}

output "crds" {
  description = "The pinned CRD manifests in one stream, applied server-side with --force-conflicts before the rest (D-0244)."
  sensitive   = true
  value       = join("\n---\n", [for name, document in local.documents : document if startswith(name, "manifest-")])
}

output "manifest" {
  description = "Every other document in one stream; it holds the seed."
  sensitive   = true
  value       = join("\n---\n", [for name, document in local.documents : document if !startswith(name, "manifest-")])
}
