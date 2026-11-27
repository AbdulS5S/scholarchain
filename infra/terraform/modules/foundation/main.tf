# Foundation: cost budget scoped to this environment's tags, optional
# cost-allocation tag activation. Required tags (project, env, owner) are
# applied to every resource through the provider default_tags in the root.

variable "name" {
  type = string
}

variable "env" {
  type = string
}

variable "budget_limit_usd" {
  type = number
}

variable "budget_notification_emails" {
  type = list(string)
}

variable "enable_cost_allocation_tags" {
  type = bool
}

resource "aws_budgets_budget" "env" {
  name         = "${var.name}-monthly"
  budget_type  = "COST"
  limit_amount = format("%.2f", var.budget_limit_usd)
  limit_unit   = "USD"
  time_unit    = "MONTHLY"

  # Values in one filter are OR-ed, so only the env tag is used. The tag must be
  # activated as a cost allocation tag before the filter matches any cost.
  cost_filter {
    name   = "TagKeyValue"
    values = [format("user:env$%s", var.env)]
  }

  dynamic "notification" {
    for_each = length(var.budget_notification_emails) > 0 ? [80, 100] : []
    content {
      comparison_operator        = "GREATER_THAN"
      threshold                  = notification.value
      threshold_type             = "PERCENTAGE"
      notification_type          = notification.value == 100 ? "FORECASTED" : "ACTUAL"
      subscriber_email_addresses = var.budget_notification_emails
    }
  }
}

resource "aws_ce_cost_allocation_tag" "tags" {
  for_each = var.enable_cost_allocation_tags ? toset(["project", "env", "owner"]) : toset([])
  tag_key  = each.value
  status   = "Active"
}
