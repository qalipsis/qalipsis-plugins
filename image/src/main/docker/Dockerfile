#
# QALIPSIS
# Copyright (C) 2025 AERIS IT Solutions GmbH
#
# Licensed under the Apache License, Version 2.0 (the "License");
# you may not use this file except in compliance with the License.
# You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.
#

ARG QALIPSIS_BASE_TAG=snapshot
FROM ghcr.io/qalipsis/base:${QALIPSIS_BASE_TAG}

# The image holds the QALIPSIS runtime, dual-licensed AGPL-3.0 or commercial; the plugins are Apache-2.0 and the
# bundled libraries keep their own licenses.
LABEL org.opencontainers.image.title="QALIPSIS with all the plugins" \
      org.opencontainers.image.licenses="AGPL-3.0-or-later" \
      org.opencontainers.image.source="https://github.com/qalipsis/qalipsis-plugins"

COPY libs /app/libs
COPY logback.xml /app/logback.xml
RUN mkdir -p /app/scenarios && chmod -R a+rX /app/libs /app/logback.xml
