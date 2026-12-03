package com.chilsuitjo.back.global.config.ssm;

import org.springframework.boot.context.config.ConfigDataResource;

final class SsmConfigDataResource extends ConfigDataResource {

  private final String appPath;

  SsmConfigDataResource(String appPath) {
    this.appPath = appPath;
  }

  String appPath() {
    return appPath;
  }

  @Override
  public boolean equals(Object other) {
    return other instanceof SsmConfigDataResource resource && resource.appPath.equals(appPath);
  }

  @Override
  public int hashCode() {
    return appPath.hashCode();
  }

  @Override
  public String toString() {
    return "homestamp-ssm:" + appPath;
  }
}
