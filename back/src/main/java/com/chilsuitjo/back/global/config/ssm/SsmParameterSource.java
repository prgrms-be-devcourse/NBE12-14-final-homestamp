package com.chilsuitjo.back.global.config.ssm;

import java.util.List;

/** Loads the parameters directly under one app path ({@link SsmAppPath}). */
@FunctionalInterface
public interface SsmParameterSource {

  List<SsmConfigParameter> loadAppParameters(String appPath);
}
