# Observability: alarm topic, alarms, log metric filter, and one overview dashboard.
# Metrics covered: EMR (transient clusters, via pipeline execution metrics and EMR namespace),
# ECS, SQS, Neptune, DynamoDB, ALB (API latency and errors), application errors (log filter),
# and the application namespace for S3 Vectors client latency and LLM usage.
# NOTE: the S3 Vectors client and LLM usage metrics are published by the application into
# names.metrics_namespace. modules/services does not emit them yet (services.metrics.enabled
# defaults to false), so those widgets stay empty until the services owner adds emission.

variable "name" {
  type = string
}

variable "region" {
  type = string
}

variable "names" {
  type = map(string)
}

variable "logs_key_arn" {
  type = string
}

variable "alarm_emails" {
  type = list(string)
}

variable "alb_arn_suffix" {
  type = string
}

variable "tg_arn_suffix" {
  type = string
}

variable "api_desired_count" {
  type = number
}

variable "queue_names" {
  type = map(string)
}

variable "state_machine_arn" {
  type = string
}

variable "neptune_cluster_id" {
  type = string
}

variable "table_names" {
  type = map(string)
}

variable "api_log_group_name" {
  type = string
}

locals {
  ns = var.names.metrics_namespace
}

resource "aws_sns_topic" "alarms" {
  name              = "${var.name}-alarms"
  kms_master_key_id = var.logs_key_arn
}

resource "aws_sns_topic_subscription" "email" {
  for_each  = toset(var.alarm_emails)
  topic_arn = aws_sns_topic.alarms.arn
  protocol  = "email"
  endpoint  = each.value
}

resource "aws_cloudwatch_log_metric_filter" "api_errors" {
  name           = "${var.name}-api-errors"
  log_group_name = var.api_log_group_name
  pattern        = "ERROR"
  metric_transformation {
    name          = "ApiErrorLogLines"
    namespace     = local.ns
    value         = "1"
    default_value = "0"
  }
}

locals {
  alarms = {
    pipeline_failed = {
      namespace = "AWS/States", metric = "ExecutionsFailed", stat = "Sum", threshold = 0, period = 300
      dims      = { StateMachineArn = var.state_machine_arn }
    }
    pipeline_timed_out = {
      namespace = "AWS/States", metric = "ExecutionsTimedOut", stat = "Sum", threshold = 0, period = 300
      dims      = { StateMachineArn = var.state_machine_arn }
    }
    pipeline_events_dlq = {
      namespace = "AWS/SQS", metric = "ApproximateNumberOfMessagesVisible", stat = "Maximum", threshold = 0, period = 300
      dims      = { QueueName = var.queue_names["dlq"] }
    }
    api_5xx = {
      namespace = "AWS/ApplicationELB", metric = "HTTPCode_Target_5XX_Count", stat = "Sum", threshold = 10, period = 300
      dims      = { LoadBalancer = var.alb_arn_suffix }
    }
    api_p95_latency = {
      namespace = "AWS/ApplicationELB", metric = "TargetResponseTime", stat = "p95", threshold = 15, period = 300
      dims      = { LoadBalancer = var.alb_arn_suffix }
    }
    neptune_capacity_high = {
      namespace = "AWS/Neptune", metric = "NCUUtilization", stat = "Average", threshold = 90, period = 300
      dims      = { DBClusterIdentifier = var.neptune_cluster_id }
    }
    api_error_logs = {
      namespace = local.ns, metric = "ApiErrorLogLines", stat = "Sum", threshold = 20, period = 300
      dims      = {}
    }
  }
  table_alarms = { for k, t in var.table_names : "dynamodb_throttle_${k}" => {
    namespace = "AWS/DynamoDB", metric = "ThrottledRequests", stat = "Sum", threshold = 0, period = 300
    dims      = { TableName = t }
  } }
}

resource "aws_cloudwatch_metric_alarm" "this" {
  for_each            = merge(local.alarms, local.table_alarms)
  alarm_name          = "${var.name}-${replace(each.key, "_", "-")}"
  namespace           = each.value.namespace
  metric_name         = each.value.metric
  dimensions          = each.value.dims
  statistic           = startswith(each.value.stat, "p") ? null : each.value.stat
  extended_statistic  = startswith(each.value.stat, "p") ? each.value.stat : null
  period              = each.value.period
  evaluation_periods  = 1
  threshold           = each.value.threshold
  comparison_operator = "GreaterThanThreshold"
  treat_missing_data  = "notBreaching"
  alarm_actions       = [aws_sns_topic.alarms.arn]
  ok_actions          = [aws_sns_topic.alarms.arn]
}

resource "aws_cloudwatch_dashboard" "overview" {
  dashboard_name = var.names.dashboard
  dashboard_body = jsonencode({
    widgets = [
      {
        type = "metric", x = 0, y = 0, width = 12, height = 6
        properties = {
          title = "API latency (ALB target response time)", region = var.region, view = "timeSeries"
          metrics = [
            ["AWS/ApplicationELB", "TargetResponseTime", "LoadBalancer", var.alb_arn_suffix, { stat = "p50" }],
            ["...", { stat = "p95" }],
          ]
        }
      },
      {
        type = "metric", x = 12, y = 0, width = 12, height = 6
        properties = {
          title = "API requests and errors", region = var.region, view = "timeSeries", stat = "Sum"
          metrics = [
            ["AWS/ApplicationELB", "RequestCount", "LoadBalancer", var.alb_arn_suffix],
            [".", "HTTPCode_Target_5XX_Count", ".", "."],
            [".", "HTTPCode_Target_4XX_Count", ".", "."],
            [local.ns, "ApiErrorLogLines"],
          ]
        }
      },
      {
        type = "metric", x = 0, y = 6, width = 12, height = 6
        properties = {
          title = "ECS api CPU / memory", region = var.region, view = "timeSeries", stat = "Average"
          metrics = [
            ["AWS/ECS", "CPUUtilization", "ClusterName", var.names.ecs_cluster, "ServiceName", var.names.api_service],
            [".", "MemoryUtilization", ".", ".", ".", "."],
          ]
        }
      },
      {
        type = "metric", x = 12, y = 6, width = 12, height = 6
        properties = {
          title = "Pipeline (Step Functions + transient EMR)", region = var.region, view = "timeSeries", stat = "Sum"
          metrics = [
            ["AWS/States", "ExecutionsStarted", "StateMachineArn", var.state_machine_arn],
            [".", "ExecutionsSucceeded", ".", "."],
            [".", "ExecutionsFailed", ".", "."],
            [".", "ExecutionsTimedOut", ".", "."],
          ]
        }
      },
      {
        type = "metric", x = 0, y = 12, width = 12, height = 6
        properties = {
          title = "Neptune serverless capacity", region = var.region, view = "timeSeries", stat = "Average"
          metrics = [
            ["AWS/Neptune", "ServerlessDatabaseCapacity", "DBClusterIdentifier", var.neptune_cluster_id],
            [".", "NCUUtilization", ".", "."],
          ]
        }
      },
      {
        type = "metric", x = 12, y = 12, width = 12, height = 6
        properties = {
          title   = "DynamoDB throttles", region = var.region, view = "timeSeries", stat = "Sum"
          metrics = [for t in values(var.table_names) : ["AWS/DynamoDB", "ThrottledRequests", "TableName", t]]
        }
      },
      {
        type = "metric", x = 0, y = 18, width = 12, height = 6
        properties = {
          title = "SQS pipeline events", region = var.region, view = "timeSeries", stat = "Maximum"
          metrics = [
            ["AWS/SQS", "ApproximateNumberOfMessagesVisible", "QueueName", var.queue_names["events"]],
            ["...", var.queue_names["dlq"]],
          ]
        }
      },
      {
        type = "metric", x = 12, y = 18, width = 12, height = 6
        properties = {
          title = "S3 Vectors client and LLM usage (application metrics; not emitted yet)", region = var.region, view = "timeSeries"
          metrics = [
            [local.ns, "S3VectorsQueryLatencyMs", { stat = "p95" }],
            [local.ns, "S3VectorsErrors", { stat = "Sum" }],
            [local.ns, "LlmRequests", { stat = "Sum" }],
            [local.ns, "LlmInputTokens", { stat = "Sum" }],
            [local.ns, "LlmOutputTokens", { stat = "Sum" }],
          ]
        }
      },
      {
        type = "metric", x = 0, y = 24, width = 24, height = 6
        properties = {
          title = "EMR clusters (transient; per running cluster)", region = var.region, view = "timeSeries", stat = "Maximum"
          metrics = [
            ["AWS/ElasticMapReduce", "IsIdle", { label = "IsIdle (any cluster)" }],
            [".", "AppsRunning"],
            [".", "TotalUnitsRunning"],
          ]
        }
      }
    ]
  })
}

output "dashboard_name" {
  value = aws_cloudwatch_dashboard.overview.dashboard_name
}

output "alarm_topic_arn" {
  value = aws_sns_topic.alarms.arn
}
