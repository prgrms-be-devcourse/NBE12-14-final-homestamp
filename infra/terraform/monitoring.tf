# 모니터링 EC2 homestamp-monitoring (04 11장 "어디서", 과정 승인 2026-11-14)
#
# - t3.micro 1대, 앱 EC2와 같은 VPC·공개 서브넷 a. 보안 그룹은 이미 있는 monitoring-sg(들어오는 규칙 없음,
#   나가는 것은 443·80과 앱 EC2의 9091·9092만)를 그대로 쓴다
# - Grafana·Prometheus 포트는 어디에도 열지 않는다. 보기는 SSM 포트 포워딩으로만(04 11장 "Grafana 보기")
# - NAT 게이트웨이가 없어 이미지·패키지·SSM에 나가려면 공인 IPv4가 필요하다. 들어오는 규칙이 없어 바깥에서는 닿지 않는다.
#   탄력적 IP는 쓰지 않는다(바깥에 알릴 주소가 없음). 끄고 켜면 공인 IP가 바뀌어도 상관없다
# - 지표·대시보드는 별도 EBS(/data)에 둔다. 서버를 다시 만들어도 볼륨은 남는다
# - 이 서버에는 k6나 시험 대상 앱을 띄우지 않는다(지표만 모은다)
# - 컨테이너가 이 역할을 쓰지 않게 IMDS 홉 제한은 1

locals {
  monitoring_user_data = <<-EOT
    #!/bin/bash
    set -euo pipefail

    for i in $(seq 1 30); do
      dnf -y install docker && break
      sleep 10
    done
    mkdir -p /etc/docker
    cat > /etc/docker/daemon.json <<'JSON'
    {
      "log-driver": "json-file",
      "log-opts": { "max-size": "10m", "max-file": "3" }
    }
    JSON
    systemctl enable --now docker

    # 스왑 2GB(04 11장 "스왑 1~2GB로 시작"). 메모리가 정말 모자랄 때만
    if [ ! -f /swapfile ]; then
      dd if=/dev/zero of=/swapfile bs=1M count=2048
      chmod 600 /swapfile
      mkswap /swapfile
      echo "/swapfile swap swap defaults 0 0" >> /etc/fstab
    fi
    swapon -a
    echo "vm.swappiness=10" > /etc/sysctl.d/99-homestamp.conf
    sysctl --system
    timedatectl set-timezone UTC

    # 데이터 볼륨: 붙을 때까지 기다렸다가, 처음이면 포맷하고 /data에 붙인다(다시 만든 서버에서는 포맷하지 않음)
    DEV=""
    for i in $(seq 1 60); do
      for d in /dev/nvme1n1 /dev/xvdf; do [ -b "$d" ] && DEV=$d && break 2; done
      sleep 5
    done
    if [ -n "$DEV" ]; then
      blkid "$DEV" >/dev/null 2>&1 || mkfs.xfs -L hsmondata "$DEV"
      mkdir -p /data
      grep -q 'LABEL=hsmondata' /etc/fstab || echo "LABEL=hsmondata /data xfs defaults,nofail 0 2" >> /etc/fstab
      mount -a
      mkdir -p /data/prometheus /data/grafana
      chown 65534:65534 /data/prometheus   # prometheus 컨테이너 사용자(nobody)
      chown 472:472 /data/grafana          # grafana 컨테이너 사용자
    fi
  EOT
}

resource "aws_iam_role" "monitoring" {
  name               = "${var.prefix}-monitoring-role"
  description        = "monitoring EC2: SSM only, no parameters except monitoring path, no secrets"
  assume_role_policy = data.aws_iam_policy_document.ec2_assume.json
}

data "aws_iam_policy_document" "monitoring" {
  # SSM 세션 기록(관리 셸 문서가 logs/ssm/에 남김, iam_ops.tf)을 이 서버의 에이전트가 쓸 수 있게
  statement {
    sid       = "OpsSsmLogsWriteOnly"
    actions   = ["s3:PutObject"]
    resources = ["arn:aws:s3:::${local.ops_bucket}/logs/ssm/*"]
  }
  statement {
    sid       = "OpsEncryptionCheckForSsmLogs"
    actions   = ["s3:GetEncryptionConfiguration"]
    resources = ["arn:aws:s3:::${local.ops_bucket}"]
  }

  # AmazonSSMManagedInstanceCore가 파라미터 읽기를 Resource "*"로 허용하므로, 모니터링 경로 밖은 명시적으로 거부한다
  # (앱·Migration·Purge 비밀값을 이 서버에서 읽지 않는다. 모니터링 경로는 Slack 웹훅을 둘 자리, 04 11장)
  statement {
    sid    = "DenyNonMonitoringParameterReads"
    effect = "Deny"
    actions = [
      "ssm:GetParameter",
      "ssm:GetParameters",
      "ssm:GetParameterHistory",
      "ssm:GetParametersByPath",
    ]
    not_resources = [
      "arn:aws:ssm:${var.region}:${data.aws_caller_identity.current.account_id}:parameter${local.param_prefix}/monitoring",
      "arn:aws:ssm:${var.region}:${data.aws_caller_identity.current.account_id}:parameter${local.param_prefix}/monitoring/*",
    ]
  }

  statement {
    sid    = "DenySecretsManagerValues"
    effect = "Deny"
    actions = [
      "secretsmanager:GetSecretValue",
      "secretsmanager:BatchGetSecretValue",
    ]
    resources = ["*"]
  }
}

resource "aws_iam_role_policy" "monitoring" {
  name   = "${var.prefix}-monitoring-policy"
  role   = aws_iam_role.monitoring.id
  policy = data.aws_iam_policy_document.monitoring.json
}

resource "aws_iam_role_policy_attachment" "monitoring_ssm_core" {
  role       = aws_iam_role.monitoring.name
  policy_arn = "arn:aws:iam::aws:policy/AmazonSSMManagedInstanceCore"
}

resource "aws_iam_instance_profile" "monitoring" {
  name = "${var.prefix}-monitoring-profile"
  role = aws_iam_role.monitoring.name
}

resource "aws_instance" "monitoring" {
  ami                         = data.aws_ssm_parameter.al2023.value
  instance_type               = "t3.micro"
  subnet_id                   = aws_subnet.public["a"].id
  vpc_security_group_ids      = [aws_security_group.monitoring.id]
  iam_instance_profile        = aws_iam_instance_profile.monitoring.name
  associate_public_ip_address = true

  credit_specification {
    cpu_credits = "standard" # 크레딧을 다 쓰면 느려질 뿐 추가 요금 없음(크레딧 잔량은 CloudWatch CPUCreditBalance로 본다)
  }

  metadata_options {
    http_endpoint               = "enabled"
    http_tokens                 = "required"
    http_put_response_hop_limit = 1
  }

  root_block_device {
    volume_type           = "gp3"
    volume_size           = 10
    encrypted             = true
    delete_on_termination = true
    tags = {
      Name = "${var.prefix}-monitoring-root"
    }
  }

  user_data = local.monitoring_user_data

  tags = {
    Name = "${var.prefix}-monitoring"
  }

  lifecycle {
    ignore_changes = [ami, user_data]
  }
}

# 지표(Prometheus 보관 15일)·Grafana 데이터. 서버와 따로 산다
resource "aws_ebs_volume" "monitoring_data" {
  availability_zone = aws_subnet.public["a"].availability_zone
  type              = "gp3"
  size              = 10
  encrypted         = true

  tags = {
    Name = "${var.prefix}-monitoring-data"
  }
}

resource "aws_volume_attachment" "monitoring_data" {
  device_name = "/dev/sdf"
  volume_id   = aws_ebs_volume.monitoring_data.id
  instance_id = aws_instance.monitoring.id
}

output "monitoring_instance_id" {
  description = "Grafana를 볼 때 SSM 포트 포워딩 대상(04 11장)"
  value       = aws_instance.monitoring.id
}
