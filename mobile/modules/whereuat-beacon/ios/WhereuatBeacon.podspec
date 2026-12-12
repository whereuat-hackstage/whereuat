Pod::Spec.new do |s|
  s.name           = 'WhereuatBeacon'
  s.version        = '1.0.0'
  s.summary        = 'WhereUAt Bluetooth beacon: advertise our id, hear the ids of phones nearby'
  s.license        = 'UNLICENSED'
  s.author         = 'WhereUAt'
  s.homepage       = 'https://github.com/whereuat-hackstage/whereuat'
  s.platforms      = { :ios => '16.4' }
  s.swift_version  = '5.9'
  s.source         = { git: 'https://github.com/whereuat-hackstage/whereuat.git' }
  s.static_framework = true

  s.dependency 'ExpoModulesCore'

  s.source_files = "**/*.swift"
  s.pod_target_xcconfig = {
    'DEFINES_MODULE' => 'YES',
    'SWIFT_COMPILATION_MODE' => 'wholemodule'
  }
end
