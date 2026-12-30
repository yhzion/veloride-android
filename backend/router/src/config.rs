use std::ffi::OsString;

#[derive(Debug, PartialEq)]
pub struct Config {
    pub router: u16,
    pub flash: u16,
    pub nano: u16,
}

impl Config {
    pub fn read(get: impl Fn(&str) -> Option<OsString>) -> Result<Self, &'static str> {
        let port = |name: &str, default: u16| match get(name) {
            None => Ok(default),
            Some(value) => value
                .to_str()
                .filter(|text| text.bytes().all(|byte| byte.is_ascii_digit()))
                .and_then(|text| text.parse::<u16>().ok())
                .filter(|port| *port != 0)
                .ok_or("invalid port setting"),
        };
        let config = Self {
            router: port("VELORIDE_ROUTER_PORT", 8104)?,
            flash: port("VELORIDE_FLASH_PORT", 8101)?,
            nano: port("VELORIDE_NANO_PORT", 8103)?,
        };
        if config.router == config.flash || config.router == config.nano {
            return Err("upstream port must differ from router port");
        }
        Ok(config)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn with(name: &'static str, value: &'static str) -> Result<Config, &'static str> {
        Config::read(|key| (key == name).then(|| value.into()))
    }

    #[test]
    fn defaults() {
        let expected = Config {
            router: 8104,
            flash: 8101,
            nano: 8103,
        };
        assert_eq!(Config::read(|_| None), Ok(expected));
    }

    #[test]
    fn refuses_invalid_and_recursive_settings() {
        for value in ["", "0", "+1", " 1", "65536", "localhost:1"] {
            assert!(with("VELORIDE_FLASH_PORT", value).is_err());
        }
        assert!(with("VELORIDE_FLASH_PORT", "8104").is_err());
        assert!(with("VELORIDE_NANO_PORT", "8104").is_err());
        assert!(with("VELORIDE_ROUTER_PORT", "8101").is_err());
    }
}
